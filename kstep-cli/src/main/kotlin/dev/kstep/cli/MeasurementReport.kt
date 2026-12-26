package dev.kstep.cli

import dev.kstep.geometry.BoundingBox
import dev.kstep.geometry.OcctAvailability
import dev.kstep.geometry.OcctKernel
import dev.kstep.geometry.ShapeMeasurement
import dev.kstep.script.ExpectationFailure
import dev.kstep.script.ExpectationValue
import dev.kstep.script.KStepModel
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** One measured (or failed) shape of a script (ADR-0188). */
internal data class ShapeMeasurementLine(
    val name: String,
    val productDefinitionId: String?,
    val line: Int?,
    val measurement: ShapeMeasurement?,
    val failure: String?,
)

internal sealed interface MeasurementReport {
    data class Available(
        val shapes: List<ShapeMeasurementLine>,
        val truncated: Boolean = false,
    ) : MeasurementReport

    data class Unavailable(
        val reason: String,
    ) : MeasurementReport
}

internal const val MAX_MEASURED_SHAPES = 64
private const val MAX_NAME_CHARS = 200

/**
 * Measures every shape registered via `shape(...)`, in its own coordinates (placements are not applied, so totals are not
 * assembly values; ADR-0188). Must run BEFORE the shapes are closed. Never invents a value: a shape that cannot be
 * measured carries a failure text instead.
 */
internal fun measureModel(model: KStepModel): MeasurementReport {
    if (model.shapes.isEmpty()) return MeasurementReport.Unavailable("the script registers no shape(...)")
    val availability = OcctKernel.availability()
    if (availability is OcctAvailability.Unavailable) return MeasurementReport.Unavailable(availability.reason)
    val lines =
        model.shapes.take(MAX_MEASURED_SHAPES).mapIndexed { index, assignment ->
            val name = model.display.clean(assignment.shapeName).ifBlank { "shape ${index + 1}" }
            val id =
                try {
                    assignment.productDefinition.id
                } catch (_: RuntimeException) {
                    null
                }
            val line = model.shapeSourceLines.getOrNull(index)
            try {
                ShapeMeasurementLine(name, id?.toString(), line, assignment.shape.measurement, null)
            } catch (e: RuntimeException) {
                ShapeMeasurementLine(name, id?.toString(), line, null, "measurement failed (${e::class.simpleName})")
            }
        }
    return MeasurementReport.Available(lines, truncated = model.shapes.size > MAX_MEASURED_SHAPES)
}

internal fun cleanText(text: String): String = text.filter { !it.isISOControl() }.take(MAX_NAME_CHARS)

internal fun boxJson(box: BoundingBox?): JsonElement =
    if (box == null) {
        JsonNull
    } else {
        buildJsonObject {
            put("minX", jsonNum(box.minX))
            put("minY", jsonNum(box.minY))
            put("minZ", jsonNum(box.minZ))
            put("maxX", jsonNum(box.maxX))
            put("maxY", jsonNum(box.maxY))
            put("maxZ", jsonNum(box.maxZ))
        }
    }

internal fun measurementJson(report: MeasurementReport): JsonObject =
    when (report) {
        is MeasurementReport.Unavailable ->
            buildJsonObject {
                put("available", false)
                put("reason", cleanText(report.reason))
            }
        is MeasurementReport.Available -> availableJson(report)
    }

private fun availableJson(report: MeasurementReport.Available): JsonObject =
    buildJsonObject {
        put("available", true)
        put("unit", "mm")
        put(
            "shapes",
            buildJsonArray {
                report.shapes.forEach { line ->
                    add(
                        buildJsonObject {
                            put("name", cleanText(line.name))
                            put(
                                "productDefinitionId",
                                line.productDefinitionId?.let { cleanText(it) }?.let { JsonPrimitive(it) } ?: JsonNull,
                            )
                            put("line", line.line?.let { JsonPrimitive(it) } ?: JsonNull)
                            val m = line.measurement
                            if (m == null) {
                                put("error", cleanText(line.failure ?: "measurement failed"))
                            } else {
                                put("volume", jsonNum(m.volume))
                                put("area", jsonNum(m.area))
                                put("boundingBox", boxJson(m.boundingBox))
                                put(
                                    "centroid",
                                    m.centroid?.let {
                                        buildJsonObject {
                                            put("x", jsonNum(it.x))
                                            put("y", jsonNum(it.y))
                                            put("z", jsonNum(it.z))
                                        }
                                    } ?: JsonNull,
                                )
                                put("centroidKind", m.centroidKind?.id?.let { JsonPrimitive(it) } ?: JsonNull)
                                put("valid", m.valid)
                                put("solidCount", m.solidCount)
                            }
                        },
                    )
                }
            },
        )
        put("shapesTruncated", report.truncated)
        val measured = report.shapes.mapNotNull { it.measurement }
        put(
            "totals",
            buildJsonObject {
                put("volume", jsonNum(measured.sumOf { it.volume }.takeIf { measured.isNotEmpty() }))
                put("area", jsonNum(measured.sumOf { it.area }.takeIf { measured.isNotEmpty() }))
                put("boundingBox", boxJson(measured.mapNotNull { it.boundingBox }.reduceOrNull { a, b -> a.union(b) }))
                put(
                    "allValid",
                    !report.truncated && measured.size == report.shapes.size && measured.all { it.valid },
                )
            },
        )
    }

internal fun measurementText(report: MeasurementReport): List<String> =
    when (report) {
        is MeasurementReport.Unavailable -> listOf("Measurements not available: ${cleanText(report.reason)}")
        is MeasurementReport.Available ->
            buildList {
                add("Measurements (mm, mm2, mm3; each shape in its own coordinates):")
                report.shapes.forEach { line ->
                    val m = line.measurement
                    if (m == null) {
                        add("  ${cleanText(line.name)}: ${cleanText(line.failure ?: "measurement failed")}")
                    } else {
                        val c =
                            m.centroid
                                ?.let { ", centroid (${it.x}, ${it.y}, ${it.z}) [${m.centroidKind?.id}]" }
                                .orEmpty()
                        add(
                            "  ${cleanText(line.name)}: volume ${m.volume}, area ${m.area}, solids ${m.solidCount}, " +
                                "valid ${m.valid}$c",
                        )
                    }
                }
                if (report.truncated) add("  (more shapes than the first $MAX_MEASURED_SHAPES, not measured)")
            }
    }

private fun valueJson(value: ExpectationValue): JsonElement =
    when (value) {
        is ExpectationValue.Scalar -> buildJsonObject { put("value", jsonNum(value.value)) }
        is ExpectationValue.Range ->
            buildJsonObject {
                put("min", jsonNum(value.min))
                put("max", jsonNum(value.max))
            }
        is ExpectationValue.Box ->
            buildJsonObject {
                put("boundingBox", boxJson(value.box))
                if (value.tolerance != null) put("tolerance", jsonNum(value.tolerance))
            }
        is ExpectationValue.Point ->
            buildJsonObject {
                put("x", jsonNum(value.x))
                put("y", jsonNum(value.y))
                put("z", jsonNum(value.z))
                if (value.tolerance != null) put("tolerance", jsonNum(value.tolerance))
            }
        is ExpectationValue.Flag -> buildJsonObject { put("value", value.value?.let { JsonPrimitive(it) } ?: JsonNull) }
        is ExpectationValue.Unavailable -> buildJsonObject { put("unavailable", cleanText(value.reason)) }
        ExpectationValue.Withheld -> buildJsonObject { put("redacted", true) }
    }

/** The `expectations` array of a `KSTEP-S-020` error document (ADR-0188). */
internal fun expectationsJson(failures: List<ExpectationFailure>) =
    buildJsonArray {
        failures.forEach { f ->
            add(
                buildJsonObject {
                    put("label", cleanText(f.label))
                    put("line", f.line?.let { JsonPrimitive(it) } ?: JsonNull)
                    put("check", f.check)
                    put("actual", valueJson(f.actual))
                    put("expected", valueJson(f.expected))
                },
            )
        }
    }
