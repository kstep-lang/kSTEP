package dev.kstep.cli

import dev.kstep.geometry.select.Point3
import dev.kstep.shape.importer.CheckedCentroid
import dev.kstep.shape.importer.CheckedValue
import dev.kstep.shape.importer.ImportedPart
import dev.kstep.shape.importer.ImportedValidationProperties
import dev.kstep.shape.importer.ValidationPropertyTolerances
import dev.kstep.shape.importer.ValidationStatus
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import java.util.Locale

// The geometric validation properties block of `kstep import` (ADR-0223), text and JSON.

private fun statusId(status: ValidationStatus): String = status.name.lowercase(Locale.ROOT)

private fun value(v: Double): String = String.format(Locale.ROOT, "%.6f", v)

private fun point(p: Point3): String = "(${value(p.x)}, ${value(p.y)}, ${value(p.z)})"

/** The text block; one summary line, then one line per value that did not pass (only if something was stated). */
internal fun validationPropertiesText(
    checked: ImportedValidationProperties?,
    parts: List<ImportedPart>,
): String {
    if (checked == null) return "Validation properties: not examined (unchecked)"
    val reason = checked.reason
    if (reason != null) return "Validation properties: unchecked ($reason)"
    val leftOut =
        listOfNotNull(
            checked.notEvaluated.takeIf { it > 0 }?.let { "$it not evaluated" },
            checked.unassigned.takeIf { it > 0 }?.let { "$it not assigned to a part" },
            checked.unrecognised.takeIf { it > 0 }?.let { "$it not recognised" },
            "list truncated".takeIf { checked.truncated },
        )
    if (checked.parts.isEmpty() && leftOut.isEmpty()) return "Validation properties: none in the file (unchecked)"
    val count = "${checked.parts.size} part(s)"
    val summary =
        if (checked.status == ValidationStatus.PASSED) {
            "Validation properties: passed ($count, volume, area, centroid)"
        } else {
            "Validation properties: ${statusId(checked.status)} ($count)"
        }
    val lines = mutableListOf(summary)
    for (part in checked.parts) {
        if (part.status == ValidationStatus.PASSED) continue
        val name = parts.getOrNull(part.partIndex)?.name ?: "part ${part.partIndex}"
        valueLine(name, "volume", "mm3", part.volume)?.let { lines += it }
        valueLine(name, "area", "mm2", part.area)?.let { lines += it }
        centroidLine(name, part.centroid)?.let { lines += it }
    }
    if (leftOut.isNotEmpty()) lines += "  left out: ${leftOut.joinToString(", ")}"
    return lines.joinToString("\n")
}

private fun valueLine(
    part: String,
    what: String,
    unit: String,
    v: CheckedValue,
): String? =
    when (v.status) {
        ValidationStatus.PASSED, ValidationStatus.PARTIAL -> null
        ValidationStatus.UNCHECKED -> "  $part  $what unchecked: ${v.reason}"
        ValidationStatus.DEVIATION ->
            "  $part  $what deviation: stated ${value(v.stated!!)} $unit, computed ${value(v.computed!!)} $unit, " +
                "deviation ${value(v.deviation!!)}, limit ${value(v.limit!!)}"
    }

private fun centroidLine(
    part: String,
    c: CheckedCentroid,
): String? =
    when (c.status) {
        ValidationStatus.PASSED, ValidationStatus.PARTIAL -> null
        ValidationStatus.UNCHECKED -> "  $part  centroid unchecked: ${c.reason}"
        ValidationStatus.DEVIATION ->
            "  $part  centroid deviation: stated ${point(c.stated!!)}, computed ${point(c.computed!!)}, " +
                "distance ${value(c.distance!!)} mm, limit ${value(c.limit!!)} mm"
    }

private fun jsonPoint(p: Point3?): JsonElement =
    if (p == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("x", jsonNum(p.x))
            put("y", jsonNum(p.y))
            put("z", jsonNum(p.z))
        }
    }

private fun jsonValue(v: CheckedValue): JsonObject =
    buildJsonObject {
        put("status", statusId(v.status))
        put("stated", jsonNum(v.stated))
        put("computed", jsonNum(v.computed))
        put("deviation", jsonNum(v.deviation))
        put("limit", jsonNum(v.limit))
        v.reason?.let { put("reason", it) }
    }

/** The `validationProperties` object of the JSON report; always present, `unchecked` when there is nothing. */
internal fun jsonValidationProperties(checked: ImportedValidationProperties?): JsonObject =
    buildJsonObject {
        put("status", statusId(checked?.status ?: ValidationStatus.UNCHECKED))
        (if (checked == null) "not examined" else checked.reason)?.let { put("reason", it) }
        put("notEvaluated", checked?.notEvaluated ?: 0)
        put("unassigned", checked?.unassigned ?: 0)
        put("unrecognised", checked?.unrecognised ?: 0)
        put("truncated", checked?.truncated ?: false)
        put(
            "tolerance",
            buildJsonObject {
                put("relative", ValidationPropertyTolerances.RELATIVE_LIMIT)
                put("centroidMm", ValidationPropertyTolerances.CENTROID_ABSOLUTE_MM)
                put("centroidRelative", ValidationPropertyTolerances.CENTROID_RELATIVE)
                put("smallPartMm", ValidationPropertyTolerances.SMALL_PART_MM)
            },
        )
        put(
            "parts",
            buildJsonArray {
                for (part in checked?.parts.orEmpty()) {
                    add(
                        buildJsonObject {
                            put("partIndex", part.partIndex)
                            put("status", statusId(part.status))
                            put("volume", jsonValue(part.volume))
                            put("area", jsonValue(part.area))
                            put(
                                "centroid",
                                buildJsonObject {
                                    val c = part.centroid
                                    put("status", statusId(c.status))
                                    put("stated", jsonPoint(c.stated))
                                    put("computed", jsonPoint(c.computed))
                                    put("distance", jsonNum(c.distance))
                                    put("limit", jsonNum(c.limit))
                                    c.reason?.let { put("reason", it) }
                                },
                            )
                        },
                    )
                }
            },
        )
    }
