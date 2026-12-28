package dev.kstep.shape.importer

import dev.kstep.geometry.select.Point3
import dev.kstep.shape.validation.MeasuredProperties
import dev.kstep.shape.validation.measuredProperties
import dev.kstep.step21.Part21EntityInstance
import kotlin.math.abs
import kotlin.math.sqrt

/** `PARTIAL` is used for parts and for the whole file only. */
enum class ValidationStatus { PASSED, PARTIAL, DEVIATION, UNCHECKED }

/** One stated value against the value computed from the geometry; [deviation] and [limit] are absolute. */
class CheckedValue(
    val status: ValidationStatus,
    val stated: Double?,
    val computed: Double?,
    val deviation: Double?,
    val limit: Double?,
    /** A fixed text, only for [ValidationStatus.UNCHECKED]. */
    val reason: String?,
)

/** As [CheckedValue] for the centroid; [distance] and [limit] in mm. */
class CheckedCentroid(
    val status: ValidationStatus,
    val stated: Point3?,
    val computed: Point3?,
    val distance: Double?,
    val limit: Double?,
    val reason: String?,
)

class PartValidation(
    val partIndex: Int,
    val status: ValidationStatus,
    val volume: CheckedValue,
    val area: CheckedValue,
    val centroid: CheckedCentroid,
)

/**
 * The geometric validation properties of an imported file, compared with the imported geometry (ADR-0223).
 * `PASSED` means: every part with geometry has all three values and each is within its limit, and nothing in the file
 * was left out. It is not a proof that the geometry is the same.
 */
class ImportedValidationProperties(
    val status: ValidationStatus,
    val parts: List<PartValidation>,
    val notEvaluated: Int,
    val unassigned: Int,
    val unrecognised: Int,
    val truncated: Boolean,
    /** A fixed text, only if the file could not be examined. */
    val reason: String? = null,
)

/** The limits of the comparison (ADR-0223), the industry values of the CAx-IF recommended practice. */
object ValidationPropertyTolerances {
    /** Volume and area, relative to the computed value. */
    const val RELATIVE_LIMIT = 0.005

    /** Centroid distance for a bounding box diagonal of at most [SMALL_PART_MM]. */
    const val CENTROID_ABSOLUTE_MM = 0.02

    /** Centroid distance for a larger part, relative to the diagonal. */
    const val CENTROID_RELATIVE = 0.001
    const val SMALL_PART_MM = 20.0
}

internal object ValidationPropertyCheck {
    private const val NOT_STATED = "not stated"

    fun unchecked(reason: String): ImportedValidationProperties =
        ImportedValidationProperties(ValidationStatus.UNCHECKED, emptyList(), 0, 0, 0, false, reason)

    /**
     * Reads and compares. Never throws except [StepImporter.LimitExceeded] from [deadline]; any other failure gives
     * [unchecked].
     */
    fun examine(
        instances: List<Part21EntityInstance>,
        parts: List<ImportedPart>,
        assemblyNames: Set<String>,
        deadline: ImportDeadline?,
    ): ImportedValidationProperties =
        try {
            val read = ValidationPropertyReader.read(instances) { deadline?.check() }
            check(read, parts, assemblyNames, deadline)
        } catch (e: StepImporter.LimitExceeded) {
            throw e
        } catch (e: RuntimeException) {
            unchecked("the validation properties could not be read")
        }

    /** [parts] are all parts with geometry. Only a part with a usable stated value is measured. */
    fun check(
        read: ValidationPropertyRead,
        parts: List<ImportedPart>,
        assemblyNames: Set<String>,
        deadline: ImportDeadline?,
        measure: (ImportedPart) -> MeasuredProperties = { measuredProperties(checkNotNull(it.shape)) },
    ): ImportedValidationProperties {
        val partsByName = parts.groupBy { it.name }
        // a file with one product definition and one part needs no name
        val onlyOne = parts.size == 1 && assemblyNames.isEmpty() && read.productDefinitionCount == 1
        val assigned = HashMap<Int, MutableList<StatedProperties>>()
        var unassigned = 0
        for ((definition, stated) in read.byProductDefinition) {
            val name = read.productNameOf[definition]
            val byName = name?.takeIf { it !in assemblyNames }?.let { partsByName[it] }?.singleOrNull()
            val part = byName ?: if (onlyOne) parts.single() else null
            if (part == null) unassigned++ else assigned.getOrPut(part.index) { ArrayList(1) }.add(stated)
        }
        val checked =
            parts.map { part ->
                val statements = assigned[part.index]
                // two product definitions for one part: neither is taken
                if (statements != null && statements.size > 1) unassigned += statements.size
                checkPart(part, statements?.singleOrNull(), deadline, measure)
            }
        val complete =
            checked.isNotEmpty() &&
                checked.all { it.status == ValidationStatus.PASSED } &&
                read.notEvaluated == 0 &&
                read.unrecognised == 0 &&
                unassigned == 0 &&
                !read.truncated
        val status =
            when {
                checked.any { it.status == ValidationStatus.DEVIATION } -> ValidationStatus.DEVIATION
                complete -> ValidationStatus.PASSED
                checked.any { it.status == ValidationStatus.PASSED || it.status == ValidationStatus.PARTIAL } ->
                    ValidationStatus.PARTIAL
                else -> ValidationStatus.UNCHECKED
            }
        return ImportedValidationProperties(
            status,
            // without any statement the parts carry no information
            if (read.present) checked else emptyList(),
            read.notEvaluated,
            unassigned,
            read.unrecognised,
            read.truncated,
        )
    }

    private fun checkPart(
        part: ImportedPart,
        stated: StatedProperties?,
        deadline: ImportDeadline?,
        measure: (ImportedPart) -> MeasuredProperties,
    ): PartValidation {
        val usable =
            stated != null &&
                (stated.volume is Stated.Value || stated.area is Stated.Value || stated.centroid is Stated.Value)
        val measured =
            if (usable) {
                deadline?.check()
                try {
                    measure(part)
                } catch (e: RuntimeException) {
                    MeasuredProperties.Unusable("measurement failed")
                }
            } else {
                null
            }
        val known = measured as? MeasuredProperties.Known
        val unusable = (measured as? MeasuredProperties.Unusable)?.reason
        val volume = compare(stated?.volume, known?.properties?.volume, unusable)
        val area = compare(stated?.area, known?.properties?.area, unusable)
        val centroid = compareCentroid(stated?.centroid, known, unusable)
        val statuses = listOf(volume.status, area.status, centroid.status)
        val status =
            when {
                ValidationStatus.DEVIATION in statuses -> ValidationStatus.DEVIATION
                statuses.all { it == ValidationStatus.PASSED } -> ValidationStatus.PASSED
                ValidationStatus.PASSED in statuses -> ValidationStatus.PARTIAL
                else -> ValidationStatus.UNCHECKED
            }
        return PartValidation(part.index, status, volume, area, centroid)
    }

    private fun compare(
        stated: Stated<Double>?,
        computed: Double?,
        unusable: String?,
    ): CheckedValue {
        fun skipped(
            value: Double?,
            reason: String,
        ) = CheckedValue(ValidationStatus.UNCHECKED, value, computed, null, null, reason)
        return when (stated) {
            null -> skipped(null, NOT_STATED)
            is Stated.Unusable -> skipped(null, stated.reason)
            is Stated.Value -> {
                if (computed == null) return skipped(stated.value, unusable ?: "not computed")
                val deviation = abs(stated.value - computed)
                val limit = ValidationPropertyTolerances.RELATIVE_LIMIT * abs(computed)
                CheckedValue(verdict(deviation, limit), stated.value, computed, deviation, limit, null)
            }
        }
    }

    private fun compareCentroid(
        stated: Stated<dev.kstep.shape.Vec3>?,
        known: MeasuredProperties.Known?,
        unusable: String?,
    ): CheckedCentroid {
        val computed = known?.properties?.centroid?.let { Point3(it.x, it.y, it.z) }

        fun skipped(
            value: Point3?,
            reason: String,
        ) = CheckedCentroid(ValidationStatus.UNCHECKED, value, computed, null, null, reason)
        return when (stated) {
            null -> skipped(null, NOT_STATED)
            is Stated.Unusable -> skipped(null, stated.reason)
            is Stated.Value -> {
                val point = Point3(stated.value.x, stated.value.y, stated.value.z)
                if (known == null) return skipped(point, unusable ?: "not computed")
                val box = known.boundingBox ?: return skipped(point, "the part has no bounding box")
                val dx = box.maxX - box.minX
                val dy = box.maxY - box.minY
                val dz = box.maxZ - box.minZ
                val diagonal = sqrt(dx * dx + dy * dy + dz * dz)
                if (!diagonal.isFinite()) return skipped(point, "the part has no bounding box")
                val limit =
                    if (diagonal <= ValidationPropertyTolerances.SMALL_PART_MM) {
                        ValidationPropertyTolerances.CENTROID_ABSOLUTE_MM
                    } else {
                        ValidationPropertyTolerances.CENTROID_RELATIVE * diagonal
                    }
                val distance = (stated.value - known.properties.centroid).norm()
                CheckedCentroid(verdict(distance, limit), point, computed, distance, limit, null)
            }
        }
    }

    // NaN and infinity never pass
    private fun verdict(
        deviation: Double,
        limit: Double,
    ): ValidationStatus = if (deviation <= limit) ValidationStatus.PASSED else ValidationStatus.DEVIATION
}
