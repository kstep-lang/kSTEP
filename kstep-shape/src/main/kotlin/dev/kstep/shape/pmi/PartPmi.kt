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

/**
 * What a face must look like for the geometric cross-check (ADR-0164 D3): a point on the plane (the centroid of
 * the face) and its unit normal, both from the face query of the shape.
 */
class PlaneProbe(
    val point: DoubleArray,
    val normal: DoubleArray,
) {
    init {
        if (point.size != 3 || normal.size != 3 || !point.all { it.isFinite() } || !normal.all { it.isFinite() }) {
            throw PmiException(PmiErrorKind.INVALID, "a plane probe needs finite 3-vectors")
        }
    }

    override fun equals(other: Any?): Boolean =
        other is PlaneProbe && point.contentEquals(other.point) && normal.contentEquals(other.normal)

    override fun hashCode(): Int = 31 * point.contentHashCode() + normal.contentHashCode()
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

/** All PMI of one part (ADR-0164 D7); bound to the part's [shape] by identity. */
class PartPmi(
    val productDefinition: ProductDefinition,
    val shape: OcctShape,
    val datums: List<PmiDatum>,
    val distances: List<PmiLinearDistance>,
) {
    init {
        PmiValidation.check(datums, distances)
    }

    val isEmpty: Boolean get() = datums.isEmpty() && distances.isEmpty()

    /** Face indices this part's PMI points at, ascending and distinct. */
    fun faceIndices(): List<Int> =
        (datums.map { it.faceIndex } + distances.flatMap { listOf(it.fromFace, it.toFace) }).distinct().sorted()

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
    ) {
        if (datums.size + distances.size > MAX_ITEMS_PER_PART) {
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
            if (!d.plusMm.isFinite() ||
                !d.minusMm.isFinite() ||
                d.plusMm < 0.0 ||
                d.minusMm < 0.0 ||
                d.plusMm > MAX_NOMINAL_MM ||
                d.minusMm > MAX_NOMINAL_MM ||
                d.plusMm + d.minusMm <= 0.0
            ) {
                throw PmiException(
                    PmiErrorKind.INVALID,
                    "a tolerance needs finite, non-negative values that are not both zero",
                )
            }
        }
    }
}
