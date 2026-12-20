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
import dev.kstep.shape.pmi.CylinderProbe
import dev.kstep.shape.pmi.FaceProbe
import dev.kstep.shape.pmi.PlaneProbe
import dev.kstep.shape.pmi.PmiDatum
import dev.kstep.shape.pmi.PmiDatumTolerance
import dev.kstep.shape.pmi.PmiDatumToleranceKind
import dev.kstep.shape.pmi.PmiErrorKind
import dev.kstep.shape.pmi.PmiException
import dev.kstep.shape.pmi.PmiFormKind
import dev.kstep.shape.pmi.PmiFormTolerance
import dev.kstep.shape.pmi.PmiLinearDistance
import dev.kstep.shape.pmi.PmiSize
import dev.kstep.shape.pmi.PmiSizeKind
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * The receiver of `pmi(part) { ... }` (ADR-0164, waves 6a to 6e). Every face is resolved right away against the shape of the part
 * with a selector that must match exactly one face (`KSTEP-S-011` otherwise); a face that is not planar, or two faces that are
 * not parallel, a diameter or radius on a face that is not a cylinder, a width between faces that are not opposite, or a
 * form tolerance on the wrong kind of face (flatness needs a plane, cylindricity and straightness need a cylinder), are
 * refused with `KSTEP-S-019` instead of being written wrongly. Parallelism, perpendicularity and position take a plane or
 * a cylinder and a list of datum labels (primary first); the labels must be defined in this or an earlier `pmi` block of
 * the part.
 */
class PmiScope internal constructor(
    private val shape: OcctShape,
) {
    internal val datums = mutableListOf<PmiDatum>()
    internal val distances = mutableListOf<PmiLinearDistance>()
    internal val sizes = mutableListOf<PmiSize>()
    internal val forms = mutableListOf<PmiFormTolerance>()
    internal val datumTolerances = mutableListOf<PmiDatumTolerance>()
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
        checkNominal("distance", nominal, computed)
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

    /**
     * The diameter of the cylindrical face [face] selects, with the tolerance +[plus] / -[minus] (millimetres, not both
     * zero; wave 6c, ADR-0164). The nominal value 2r is computed; a given [nominal] is only compared (1e-6 mm).
     */
    fun diameter(
        face: FaceSelector,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::cylindrical)
        addRound(PmiSizeKind.DIAMETER, index, info, plus, minus, nominal)
    }

    /** [diameter] of a cylindrical face named in the END shape of the feature sequence [of] (wave 6c). */
    fun diameter(
        face: FaceReference,
        of: FeatureSequence,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::cylindrical).single()
        addRound(PmiSizeKind.DIAMETER, index, info, plus, minus, nominal)
    }

    /** The radius of the cylindrical face [face] selects; as [diameter] with the nominal value r (wave 6c). */
    fun radius(
        face: FaceSelector,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::cylindrical)
        addRound(PmiSizeKind.RADIUS, index, info, plus, minus, nominal)
    }

    /** [radius] of a cylindrical face named in the END shape of the feature sequence [of] (wave 6c). */
    fun radius(
        face: FaceReference,
        of: FeatureSequence,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::cylindrical).single()
        addRound(PmiSizeKind.RADIUS, index, info, plus, minus, nominal)
    }

    /**
     * The width between two opposite, parallel planar faces (their normals point away from each other, as the walls of a
     * slot or the sides of a plate do), with the tolerance +[plus] / -[minus] (wave 6c, ADR-0164). The nominal value is the
     * distance of the planes; faces that face the same way are refused, use [distance] for them.
     */
    fun width(
        from: FaceSelector,
        to: FaceSelector,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (fromIndex, fromInfo) = resolve(from, tolerance)
        val (toIndex, toInfo) = resolve(to, tolerance)
        addWidth(fromIndex, fromInfo, toIndex, toInfo, plus, minus, nominal)
    }

    /** [width] between two faces named in the END shape of the feature sequence [of] (wave 6c). */
    fun width(
        from: FaceReference,
        to: FaceReference,
        of: FeatureSequence,
        plus: Double,
        minus: Double,
        nominal: Double? = null,
    ) {
        val (f, t) = resolveNamed(of, listOf(from, to))
        addWidth(f.first, f.second, t.first, t.second, plus, minus, nominal)
    }

    /**
     * The flatness of the planar face [face] selects: a tolerance zone [zone] millimetres wide, given by the author (wave
     * 6d, ADR-0164).
     */
    fun flatness(
        face: FaceSelector,
        zone: Double,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance)
        forms += PmiFormTolerance(PmiFormKind.FLATNESS, index, zone, probe(index, info))
    }

    /** [flatness] of a planar face named in the END shape of the feature sequence [of] (wave 6d). */
    fun flatness(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
    ) {
        val (index, info) = resolveNamed(of, listOf(face)).single()
        forms += PmiFormTolerance(PmiFormKind.FLATNESS, index, zone, probe(index, info))
    }

    /** The cylindricity of the cylindrical face [face] selects, with a tolerance zone [zone] mm wide (wave 6d). */
    fun cylindricity(
        face: FaceSelector,
        zone: Double,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::cylindrical)
        addCylinderForm(PmiFormKind.CYLINDRICITY, index, info, zone)
    }

    /** [cylindricity] of a cylindrical face named in the END shape of the feature sequence [of] (wave 6d). */
    fun cylindricity(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::cylindrical).single()
        addCylinderForm(PmiFormKind.CYLINDRICITY, index, info, zone)
    }

    /**
     * The straightness of the surface lines of the cylindrical face [face] selects, with a tolerance zone [zone] mm wide
     * (wave 6d). Planes are refused, because the direction of the lines would be ambiguous.
     */
    fun straightness(
        face: FaceSelector,
        zone: Double,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::straightLined)
        addCylinderForm(PmiFormKind.STRAIGHTNESS, index, info, zone)
    }

    /** [straightness] of a cylindrical face named in the END shape of the feature sequence [of] (wave 6d). */
    fun straightness(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::straightLined).single()
        addCylinderForm(PmiFormKind.STRAIGHTNESS, index, info, zone)
    }

    /**
     * The parallelism of the planar or cylindrical face [face] selects to the datum system [datums] (labels, primary
     * first, 1 to 3), with a tolerance zone [zone] mm wide (wave 6e, ADR-0164). The face must be parallel to the primary
     * datum (the axis of a cylinder lies parallel to the datum plane).
     */
    fun parallelism(
        face: FaceSelector,
        zone: Double,
        datums: List<String>,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::planeOrCylinder)
        addDatumTolerance(PmiDatumToleranceKind.PARALLELISM, index, info, zone, datums)
    }

    /** [parallelism] of a face named in the END shape of the feature sequence [of] (wave 6e). */
    fun parallelism(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
        datums: List<String>,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::planeOrCylinder).single()
        addDatumTolerance(PmiDatumToleranceKind.PARALLELISM, index, info, zone, datums)
    }

    /**
     * The perpendicularity of the planar or cylindrical face [face] selects to the datum system [datums]; as
     * [parallelism]. The face must be perpendicular to the primary datum (the axis of a cylinder stands on the datum plane).
     */
    fun perpendicularity(
        face: FaceSelector,
        zone: Double,
        datums: List<String>,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::planeOrCylinder)
        addDatumTolerance(PmiDatumToleranceKind.PERPENDICULARITY, index, info, zone, datums)
    }

    /** [perpendicularity] of a face named in the END shape of the feature sequence [of] (wave 6e). */
    fun perpendicularity(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
        datums: List<String>,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::planeOrCylinder).single()
        addDatumTolerance(PmiDatumToleranceKind.PERPENDICULARITY, index, info, zone, datums)
    }

    /**
     * The position of the planar or cylindrical face [face] selects relative to the datum system [datums]; as
     * [parallelism]. The orientation is not checked and no basic dimensions are written: the model geometry is taken as
     * the true position (ADR-0164).
     */
    fun position(
        face: FaceSelector,
        zone: Double,
        datums: List<String>,
        tolerance: SelectionTolerance = SelectionTolerance(),
    ) {
        val (index, info) = resolve(face, tolerance, ::planeOrCylinder)
        addDatumTolerance(PmiDatumToleranceKind.POSITION, index, info, zone, datums)
    }

    /** [position] of a face named in the END shape of the feature sequence [of] (wave 6e). */
    fun position(
        face: FaceReference,
        of: FeatureSequence,
        zone: Double,
        datums: List<String>,
    ) {
        val (index, info) = resolveNamed(of, listOf(face), ::planeOrCylinder).single()
        addDatumTolerance(PmiDatumToleranceKind.POSITION, index, info, zone, datums)
    }

    private fun addDatumTolerance(
        kind: PmiDatumToleranceKind,
        index: Int,
        info: FaceInfo,
        zone: Double,
        labels: List<String>,
    ) {
        datumTolerances += PmiDatumTolerance(kind, index, zone, labels.toList(), probeOf(index, info))
    }

    private fun probeOf(
        index: Int,
        info: FaceInfo,
    ): FaceProbe = if (info.kind == FaceKind.CYLINDER) cylinderProbe(info) else probe(index, info)

    private fun planeOrCylinder(index: Int): Pair<Int, FaceInfo> {
        val info = shape.faces[index]
        if (info.kind == FaceKind.PLANE && info.normal != null) return index to info
        val need = "parallelism, perpendicularity and position need a plane or a cylinder"
        if (info.kind == FaceKind.CYLINDER) return requireCylinder(index, need)
        throw PmiException(
            PmiErrorKind.UNSUPPORTED_FACE,
            "face $index is neither planar nor cylindrical (${info.kind}); $need (ADR-0164)",
        )
    }

    private fun addCylinderForm(
        kind: PmiFormKind,
        index: Int,
        info: FaceInfo,
        zone: Double,
    ) {
        forms += PmiFormTolerance(kind, index, zone, cylinderProbe(info))
    }

    private fun cylinderProbe(info: FaceInfo): CylinderProbe {
        val a = info.axis!!
        val p = info.axisPoint!!
        return CylinderProbe(doubleArrayOf(p.x, p.y, p.z), doubleArrayOf(a.x, a.y, a.z), info.radius!!)
    }

    private fun addRound(
        kind: PmiSizeKind,
        index: Int,
        info: FaceInfo,
        plus: Double,
        minus: Double,
        nominal: Double?,
    ) {
        val r = info.radius!!
        val computed = if (kind == PmiSizeKind.DIAMETER) 2.0 * r else r
        val label = kind.name.lowercase()
        checkNominal(label, nominal, computed)
        sizes += PmiSize(kind, listOf(index), computed, plus, minus, listOf(cylinderProbe(info)))
    }

    private fun addWidth(
        fromIndex: Int,
        fromInfo: FaceInfo,
        toIndex: Int,
        toInfo: FaceInfo,
        plus: Double,
        minus: Double,
        nominal: Double?,
    ) {
        if (fromIndex == toIndex) {
            throw PmiException(PmiErrorKind.INVALID, "width: both selectors resolve to the same face ($fromIndex)")
        }
        val n1 = fromInfo.normal!!
        val n2 = toInfo.normal!!
        val crossLength =
            sqrt(
                square(n1.y * n2.z - n1.z * n2.y) + square(n1.z * n2.x - n1.x * n2.z) +
                    square(n1.x * n2.y - n1.y * n2.x),
            )
        if (crossLength > PARALLEL_TOLERANCE) {
            throw PmiException(PmiErrorKind.INVALID, "width: faces $fromIndex and $toIndex are not parallel")
        }
        if (n1.x * n2.x + n1.y * n2.y + n1.z * n2.z >= 0.0) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "width: faces $fromIndex and $toIndex face the same way; a width needs two opposite faces, " +
                    "use distance(...) for them",
            )
        }
        val c1 = fromInfo.centroid
        val c2 = toInfo.centroid
        val computed = abs((c2.x - c1.x) * n1.x + (c2.y - c1.y) * n1.y + (c2.z - c1.z) * n1.z)
        checkNominal("width", nominal, computed)
        sizes +=
            PmiSize(
                PmiSizeKind.WIDTH,
                listOf(fromIndex, toIndex),
                computed,
                plus,
                minus,
                listOf(probe(fromIndex, fromInfo), probe(toIndex, toInfo)),
            )
    }

    private fun checkNominal(
        label: String,
        given: Double?,
        computed: Double,
    ) {
        if (given != null && (!given.isFinite() || abs(given - computed) > NOMINAL_TOLERANCE)) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "$label: the given nominal value $given mm does not match the geometry ($computed mm)",
            )
        }
    }

    private fun cylindrical(index: Int): Pair<Int, FaceInfo> =
        requireCylinder(index, "a diameter, radius or cylindricity needs a cylinder face")

    private fun straightLined(index: Int): Pair<Int, FaceInfo> =
        requireCylinder(index, "straightness is covered only on cylinder faces")

    private fun requireCylinder(
        index: Int,
        need: String,
    ): Pair<Int, FaceInfo> {
        val info = shape.faces[index]
        val r = info.radius
        if (info.kind != FaceKind.CYLINDER ||
            info.axis == null ||
            info.axisPoint == null ||
            r == null ||
            !r.isFinite() ||
            r <= 0.0
        ) {
            throw PmiException(
                PmiErrorKind.UNSUPPORTED_FACE,
                "face $index is not cylindrical (${info.kind}); $need (ADR-0164)",
            )
        }
        return index to info
    }

    private fun resolve(
        selector: FaceSelector,
        tolerance: SelectionTolerance,
        require: (Int) -> Pair<Int, FaceInfo> = ::planar,
    ): Pair<Int, FaceInfo> = require(OcctKernel.selectFaces(shape, selector, 1, tolerance).single())

    /** Resolves [refs] against the end shape of [sequence], checks it is this part's shape, and maps the indices. */
    private fun resolveNamed(
        sequence: FeatureSequence,
        refs: List<FaceReference>,
        require: (Int) -> Pair<Int, FaceInfo> = ::planar,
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
            require(index)
        }
    }

    private fun planar(index: Int): Pair<Int, FaceInfo> {
        val info = shape.faces[index]
        if (info.kind != FaceKind.PLANE || info.normal == null) {
            throw PmiException(
                PmiErrorKind.UNSUPPORTED_FACE,
                "face $index is not planar (${info.kind}); a datum, distance, width or flatness needs a planar face (ADR-0164)",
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
