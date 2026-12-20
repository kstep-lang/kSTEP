package dev.kstep.shape.pmi

import dev.kstep.generated.ap242v1.ProductDefinition
import dev.kstep.geometry.OcctShape

/** Why a PMI request was refused (ADR-0164). */
enum class PmiErrorKind {
    /** A value, label or count is outside what this wave writes. */
    INVALID,

    /** A face is not one this wave can annotate (not planar) or its STEP entity could not be verified. */
    UNSUPPORTED_FACE,

    /** A face index or a part does not exist, or the PMI belongs to a different shape than the one exported. */
    TARGET,
}

/** A PMI refusal; the message is fixed text plus counts and indices, never a value read from a file. */
class PmiException(
    val kind: PmiErrorKind,
    message: String,
) : RuntimeException(message)

/** What a face must look like for the geometric cross-check (ADR-0164 D3); a plane or a cylinder. */
sealed interface FaceProbe

/**
 * What a planar face must look like for the geometric cross-check (ADR-0164 D3): a point on the plane (the centroid of
 * the face) and its unit normal, both from the face query of the shape.
 */
class PlaneProbe(
    val point: DoubleArray,
    val normal: DoubleArray,
) : FaceProbe {
    init {
        if (point.size != 3 || normal.size != 3 || !point.all { it.isFinite() } || !normal.all { it.isFinite() }) {
            throw PmiException(PmiErrorKind.INVALID, "a plane probe needs finite 3-vectors")
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PlaneProbe && point.contentEquals(other.point) && normal.contentEquals(other.normal)

    override fun hashCode(): Int = 31 * point.contentHashCode() + normal.contentHashCode()
}

/**
 * What a cylindrical face must look like for the geometric cross-check (ADR-0164 D3, wave 6c): a point on the axis
 * (its position along the axis is arbitrary), the axis direction (sign is irrelevant) and the radius.
 */
class CylinderProbe(
    val axisPoint: DoubleArray,
    val axis: DoubleArray,
    val radius: Double,
) : FaceProbe {
    init {
        if (axisPoint.size != 3 ||
            axis.size != 3 ||
            !axisPoint.all { it.isFinite() } ||
            !axis.all { it.isFinite() } ||
            !radius.isFinite() ||
            radius <= 0.0
        ) {
            throw PmiException(PmiErrorKind.INVALID, "a cylinder probe needs finite 3-vectors and a positive radius")
        }
    }

    override fun equals(other: Any?): Boolean =
        other is CylinderProbe &&
            axisPoint.contentEquals(other.axisPoint) &&
            axis.contentEquals(other.axis) &&
            radius == other.radius

    override fun hashCode(): Int = 31 * (31 * axisPoint.contentHashCode() + axis.contentHashCode()) + radius.hashCode()
}

/** A datum letter on one planar face; [faceIndex] is the face index of the shape (`TopExp::MapShapes(FACE)` order). */
data class PmiDatum(
    val label: String,
    val faceIndex: Int,
    val expected: PlaneProbe,
)

/**
 * The distance between two parallel planar faces with a plus/minus tolerance, in millimetres. [nominalMm] is the value
 * computed from the geometry (ADR-0164 D5), never an independent input.
 */
data class PmiLinearDistance(
    val fromFace: Int,
    val toFace: Int,
    val nominalMm: Double,
    val plusMm: Double,
    val minusMm: Double,
    val from: PlaneProbe,
    val to: PlaneProbe,
)

/** The kind of a semantic size (ADR-0164 wave 6c); [stepName] is the name of the written `DIMENSIONAL_SIZE`. */
enum class PmiSizeKind(
    internal val stepName: String,
    val faceCount: Int,
) {
    DIAMETER("diameter", 1),
    RADIUS("radius", 1),
    WIDTH(WIDTH_NAME, 2),
}

// ADR-0164 TBC-10: OCCT's size list has no "width"; its closest entry is "thickness".
internal const val WIDTH_NAME: String = "thickness"

/**
 * A size with a plus/minus tolerance in millimetres: the diameter or radius of one cylindrical face, or the width
 * between two opposite parallel planar faces. [nominalMm] is computed from the geometry (ADR-0164 D5). [probes] is
 * parallel to [faces]: a [CylinderProbe] for a diameter or radius, a [PlaneProbe] for a width.
 */
data class PmiSize(
    val kind: PmiSizeKind,
    val faces: List<Int>,
    val nominalMm: Double,
    val plusMm: Double,
    val minusMm: Double,
    val probes: List<FaceProbe>,
)

/** A form tolerance without datum (ADR-0164 wave 6d). */
enum class PmiFormKind(
    internal val entityName: String,
) {
    FLATNESS("FLATNESS_TOLERANCE"),
    CYLINDRICITY("CYLINDRICITY_TOLERANCE"),
    STRAIGHTNESS("STRAIGHTNESS_TOLERANCE"),
}

/**
 * A form tolerance on one face. [zoneMm], the width of the tolerance zone in millimetres, is given by the author (it is
 * not computed from the geometry). [probe] is a [PlaneProbe] for flatness and a [CylinderProbe] for cylindricity and
 * straightness.
 */
data class PmiFormTolerance(
    val kind: PmiFormKind,
    val face: Int,
    val zoneMm: Double,
    val probe: FaceProbe,
)

/** All PMI of one part (ADR-0164 D7); bound to the part's [shape] by identity. */
class PartPmi(
    val productDefinition: ProductDefinition,
    val shape: OcctShape,
    val datums: List<PmiDatum>,
    val distances: List<PmiLinearDistance>,
    val sizes: List<PmiSize> = emptyList(),
    val forms: List<PmiFormTolerance> = emptyList(),
) {
    init {
        PmiValidation.check(datums, distances, sizes, forms)
    }

    val isEmpty: Boolean get() = datums.isEmpty() && distances.isEmpty() && sizes.isEmpty() && forms.isEmpty()

    /** Face indices this part's PMI points at, ascending and distinct. */
    fun faceIndices(): List<Int> =
        (
            datums.map { it.faceIndex } + distances.flatMap { listOf(it.fromFace, it.toFace) } +
                sizes.flatMap { it.faces } + forms.map { it.face }
        ).distinct().sorted()

    companion object {
        const val MAX_ITEMS_PER_PART: Int = PmiValidation.MAX_ITEMS_PER_PART
        const val MAX_NOMINAL_MM: Double = PmiValidation.MAX_NOMINAL_MM
    }
}

/** The checks of [PartPmi], usable without a shape (ADR-0164). */
internal object PmiValidation {
    const val MAX_ITEMS_PER_PART: Int = 256
    const val MAX_NOMINAL_MM: Double = 1e6
    private val LABEL = Regex("^[A-Z]{1,3}$")
    private val FORBIDDEN_LETTERS = setOf('I', 'O', 'Q')

    fun check(
        datums: List<PmiDatum>,
        distances: List<PmiLinearDistance>,
        sizes: List<PmiSize> = emptyList(),
        forms: List<PmiFormTolerance> = emptyList(),
    ) {
        if (datums.size + distances.size + sizes.size + forms.size > MAX_ITEMS_PER_PART) {
            throw PmiException(PmiErrorKind.INVALID, "too many PMI items for one part (limit $MAX_ITEMS_PER_PART)")
        }
        val labels = HashSet<String>()
        val faces = HashSet<Int>()
        for (d in datums) {
            if (!LABEL.matches(d.label) || d.label.any { it in FORBIDDEN_LETTERS }) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a datum label is 1 to 3 capital letters A-Z without I, O and Q",
                )
            }
            if (!labels.add(d.label)) throw PmiException(PmiErrorKind.INVALID, "datum '${d.label}' is defined twice")
            if (d.faceIndex < 0) throw PmiException(PmiErrorKind.TARGET, "a face index must not be negative")
            if (!faces.add(d.faceIndex)) {
                throw PmiException(PmiErrorKind.INVALID, "face ${d.faceIndex} carries more than one datum")
            }
        }
        val pairs = HashSet<Pair<Int, Int>>()
        for (d in distances) {
            if (d.fromFace < 0 ||
                d.toFace < 0
            ) {
                throw PmiException(PmiErrorKind.TARGET, "a face index must not be negative")
            }
            if (d.fromFace == d.toFace) throw PmiException(PmiErrorKind.INVALID, "a distance needs two different faces")
            if (!pairs.add(minOf(d.fromFace, d.toFace) to maxOf(d.fromFace, d.toFace))) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "the distance from face ${d.fromFace} to ${d.toFace} is defined twice",
                )
            }
            if (!d.nominalMm.isFinite() || d.nominalMm <= 0.0 || d.nominalMm > MAX_NOMINAL_MM) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a nominal distance must be finite, positive and at most $MAX_NOMINAL_MM mm",
                )
            }
            checkTolerance(d.plusMm, d.minusMm)
        }
        checkSizes(sizes)
        checkForms(forms)
    }

    private fun checkForms(forms: List<PmiFormTolerance>) {
        val seen = HashSet<Pair<PmiFormKind, Int>>()
        for (f in forms) {
            val label = f.kind.name.lowercase()
            if (f.face < 0) throw PmiException(PmiErrorKind.TARGET, "a face index must not be negative")
            val planar = f.kind == PmiFormKind.FLATNESS
            val probeOk = if (planar) f.probe is PlaneProbe else f.probe is CylinderProbe
            if (!probeOk) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a $label tolerance needs " + (if (planar) "a plane probe" else "a cylinder probe"),
                )
            }
            if (!f.zoneMm.isFinite() || f.zoneMm <= 0.0 || f.zoneMm > MAX_NOMINAL_MM) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a tolerance zone must be finite, positive and at most $MAX_NOMINAL_MM mm",
                )
            }
            if (!seen.add(f.kind to f.face)) {
                throw PmiException(PmiErrorKind.INVALID, "the $label of face ${f.face} is defined twice")
            }
        }
    }

    private fun checkTolerance(
        plus: Double,
        minus: Double,
    ) {
        if (!plus.isFinite() ||
            !minus.isFinite() ||
            plus < 0.0 ||
            minus < 0.0 ||
            plus > MAX_NOMINAL_MM ||
            minus > MAX_NOMINAL_MM ||
            plus + minus <= 0.0
        ) {
            throw PmiException(
                PmiErrorKind.INVALID,
                "a tolerance needs finite, non-negative values that are not both zero",
            )
        }
    }

    private fun checkSizes(sizes: List<PmiSize>) {
        val seen = HashSet<List<Int>>()
        for (z in sizes) {
            if (z.faces.size != z.kind.faceCount || z.probes.size != z.faces.size) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a ${z.kind.name.lowercase()} needs exactly ${z.kind.faceCount} face(s) with one probe each",
                )
            }
            if (z.faces.any { it < 0 }) throw PmiException(PmiErrorKind.TARGET, "a face index must not be negative")
            if (z.kind == PmiSizeKind.WIDTH && z.faces[0] == z.faces[1]) {
                throw PmiException(PmiErrorKind.INVALID, "a width needs two different faces")
            }
            val probeOk =
                if (z.kind ==
                    PmiSizeKind.WIDTH
                ) {
                    z.probes.all { it is PlaneProbe }
                } else {
                    z.probes.all { it is CylinderProbe }
                }
            if (!probeOk) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a ${z.kind.name.lowercase()} needs " +
                        (if (z.kind == PmiSizeKind.WIDTH) "plane probes" else "a cylinder probe"),
                )
            }
            if (!seen.add(z.faces.sorted())) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "the size of face(s) ${z.faces.joinToString(", ")} is defined twice",
                )
            }
            if (!z.nominalMm.isFinite() || z.nominalMm <= 0.0 || z.nominalMm > MAX_NOMINAL_MM) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a nominal size must be finite, positive and at most $MAX_NOMINAL_MM mm",
                )
            }
            checkTolerance(z.plusMm, z.minusMm)
        }
    }
}
