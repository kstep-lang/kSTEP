package dev.kstep.cli

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.ByteOrder

// The checks and the report `print-job-report/0` of `kstep print-job` (ADR-0222). The report has no clock and no
// absolute path, and it is written in one canonical form: what cannot be written back byte for byte is not accepted.

data class AxisRange(
    val min: Double,
    val max: Double,
)

/** The limits the user gave; nothing is assumed. */
data class PrintLimits(
    val x: AxisRange,
    val y: AxisRange,
    val z: AxisRange,
    val maxNozzle: Double,
    val maxBed: Double,
)

internal enum class CheckStatus(
    val id: String,
) {
    PASSED("passed"),
    FAILED("failed"),
    NOT_CHECKED("not_checked"),
}

internal enum class PrintVerdict(
    val id: String,
    val exitCode: Int,
) {
    PASSED("passed", 0),
    FAILED("failed", 3),
    INCOMPLETE("incomplete", 4),
}

internal data class PrintCheck(
    val id: String,
    val status: CheckStatus,
    val detail: String,
)

internal data class StlBounds(
    val x: AxisRange,
    val y: AxisRange,
    val z: AxisRange,
)

internal data class SlicerInfo(
    val name: String,
    val sha256: String,
    val arguments: List<String>,
    val exitCode: Int,
)

internal data class PrintJobReport(
    val kstepVersion: String,
    val verdict: PrintVerdict,
    val limits: PrintLimits,
    val files: Map<String, String>,
    val inputs: List<Pair<String, String>>,
    val slicer: SlicerInfo,
    val generator: String?,
    val checks: List<PrintCheck>,
)

internal const val PRINT_JOB_NOTICE: String =
    "Only the listed checks were made. This does not say that the job is safe to print."

internal val PRINT_JOB_NOT_COVERED: List<String> =
    listOf(
        "liability",
        "overhangs and supports",
        "collisions",
        "the printer's own moves (G28, G29, macros)",
        "suitability of material and profile",
        "strength",
        "firmware",
    )

private const val REPORT_SCHEMA = "print-job-report/0"
private const val STL_HEADER_BYTES = 84
private const val STL_RECORD_BYTES = 50
private const val MESH_CHECK = "mesh-closed"

/** The one check that cannot be repeated from the STL file: it comes from the mesh export. */
internal fun meshCheck(watertight: Boolean): PrintCheck =
    if (watertight) {
        PrintCheck(MESH_CHECK, CheckStatus.PASSED, "the exported mesh is closed")
    } else {
        PrintCheck(MESH_CHECK, CheckStatus.FAILED, "the exported mesh is not closed")
    }

/** The bounds of the binary STL that was handed to the slicer. */
internal fun stlBounds(bytes: ByteArray): StlBounds {
    require(bytes.size >= STL_HEADER_BYTES) { "the STL file is too short" }
    val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    val triangles = buffer.getInt(STL_HEADER_BYTES - 4).toLong() and 0xFFFF_FFFFL
    require(triangles > 0 && STL_HEADER_BYTES + triangles * STL_RECORD_BYTES == bytes.size.toLong()) {
        "the STL file is not a binary STL file"
    }
    val min = DoubleArray(3) { Double.POSITIVE_INFINITY }
    val max = DoubleArray(3) { Double.NEGATIVE_INFINITY }
    for (t in 0 until triangles.toInt()) {
        val record = STL_HEADER_BYTES + t * STL_RECORD_BYTES
        for (corner in 0 until 3) {
            for (axis in 0 until 3) {
                // 12 bytes of normal, then three corners of three floats.
                val value = buffer.getFloat(record + 12 + corner * 12 + axis * 4).toDouble()
                require(value.isFinite()) { "the STL file has a coordinate that is not a number" }
                min[axis] = minOf(min[axis], value)
                max[axis] = maxOf(max[axis], value)
            }
        }
    }
    return StlBounds(AxisRange(min[0], max[0]), AxisRange(min[1], max[1]), AxisRange(min[2], max[2]))
}

internal fun fileChecks(
    stl: StlBounds,
    gcode: GcodeFacts,
    limits: PrintLimits,
): List<PrintCheck> =
    listOf(
        fitsVolume(stl, limits),
        readableCheck(gcode),
        extrudesCheck(gcode),
        commandsCheck(gcode),
        positionsCheck(gcode, limits),
        temperatureCheck("gcode-nozzle-temperature", gcode, gcode.maxNozzle, limits.maxNozzle),
        temperatureCheck("gcode-bed-temperature", gcode, gcode.maxBed, limits.maxBed),
    )

private fun passed(
    id: String,
    detail: String,
) = PrintCheck(id, CheckStatus.PASSED, detail)

private fun failed(
    id: String,
    detail: String,
) = PrintCheck(id, CheckStatus.FAILED, detail)

private fun open(
    id: String,
    detail: String,
) = PrintCheck(id, CheckStatus.NOT_CHECKED, detail)

private fun number(value: Double): String = BigDecimal.valueOf(value).stripTrailingZeros().toPlainString()

private fun range(value: AxisRange): String = "${number(value.min)}..${number(value.max)}"

private fun fitsVolume(
    stl: StlBounds,
    limits: PrintLimits,
): PrintCheck {
    val sizes = listOf(stl.x, stl.y, stl.z).map { it.max - it.min }
    val room = listOf(limits.x, limits.y, limits.z).map { it.max - it.min }
    val detail =
        "size ${sizes.joinToString(" x ", transform = ::number)} mm, room " +
            "${room.joinToString(" x ", transform = ::number)} mm (no rotation is tried)"
    return if (sizes.indices.all { sizes[it] <= room[it] }) {
        passed("model-fits-volume", detail)
    } else {
        failed("model-fits-volume", detail)
    }
}

private fun readableCheck(gcode: GcodeFacts): PrintCheck =
    if (gcode.readable) {
        passed("gcode-readable", "text G-code")
    } else {
        open("gcode-readable", "binary G-code, a very long line or a NUL byte; the content is not read")
    }

private const val NOT_READ = "the G-code is not read"

private fun extrudesCheck(gcode: GcodeFacts): PrintCheck =
    when {
        !gcode.readable -> open("gcode-extrudes", NOT_READ)
        gcode.extrudes -> passed("gcode-extrudes", "there are moves that extrude")
        else -> failed("gcode-extrudes", "no move with extrusion was found")
    }

private fun commandsCheck(gcode: GcodeFacts): PrintCheck =
    when {
        !gcode.readable -> open("gcode-commands-known", NOT_READ)
        gcode.unknownCommands.isEmpty() -> passed("gcode-commands-known", "every command is known")
        else -> open("gcode-commands-known", "not known: ${gcode.unknownCommands.joinToString(", ")}")
    }

private fun positionsCheck(
    gcode: GcodeFacts,
    limits: PrintLimits,
): PrintCheck {
    val id = "gcode-positions"
    val axes = listOf("x" to (gcode.x to limits.x), "y" to (gcode.y to limits.y), "z" to (gcode.z to limits.z))
    val detail =
        axes.joinToString("; ") { (name, pair) ->
            val found = pair.first?.let(::range) ?: "none"
            "$name $found within ${range(pair.second)}"
        }
    val outside =
        axes.any { (_, pair) ->
            val found = pair.first
            found != null && (found.min < pair.second.min || found.max > pair.second.max)
        }
    // A value outside the limit is a failure even when other things are not understood.
    if (outside) return failed(id, detail)
    if (!gcode.readable) return open(id, NOT_READ)
    if (gcode.positionGaps.isNotEmpty()) {
        return open(
            id,
            "$detail; not checked: ${gcode.positionGaps.joinToString(", ")}",
        )
    }
    if (axes.any { it.second.first == null }) return open(id, "$detail; an axis never moves")
    return passed(id, detail)
}

private fun temperatureCheck(
    id: String,
    gcode: GcodeFacts,
    found: Double?,
    limit: Double,
): PrintCheck {
    if (found != null && found > limit) return failed(id, "highest ${number(found)} C, limit ${number(limit)} C")
    if (!gcode.readable) return open(id, NOT_READ)
    if (gcode.temperatureGaps.isNotEmpty()) return open(id, "not checked: ${gcode.temperatureGaps.joinToString(", ")}")
    if (found == null) return open(id, "no temperature is set")
    return passed(id, "highest ${number(found)} C, limit ${number(limit)} C")
}

internal fun verdictOf(checks: List<PrintCheck>): PrintVerdict =
    when {
        checks.any { it.status == CheckStatus.FAILED } -> PrintVerdict.FAILED
        checks.any { it.status == CheckStatus.NOT_CHECKED } -> PrintVerdict.INCOMPLETE
        else -> PrintVerdict.PASSED
    }

internal fun checkLine(check: PrintCheck): String =
    printableReport("  ${check.status.id.padEnd(STATUS_COLUMN)}${check.id}: ${check.detail}", keepBreaks = false)

private const val STATUS_COLUMN = 12

internal val PRETTY_JSON = Json { prettyPrint = true }

internal fun printJobReportJson(report: PrintJobReport): String {
    val document =
        buildJsonObject {
            put("schema", REPORT_SCHEMA)
            put("kstepVersion", report.kstepVersion)
            put("verdict", report.verdict.id)
            putJsonObject("limits") {
                putAxis("x", report.limits.x)
                putAxis("y", report.limits.y)
                putAxis("z", report.limits.z)
                put("maxNozzle", report.limits.maxNozzle)
                put("maxBed", report.limits.maxBed)
            }
            putJsonObject("files") { report.files.forEach { (name, hash) -> put(name, hash) } }
            putJsonArray("inputs") {
                for ((path, hash) in report.inputs) {
                    addJsonObject {
                        put("path", path)
                        put("sha256", hash)
                    }
                }
            }
            putJsonObject("slicer") {
                put("name", report.slicer.name)
                put("sha256", report.slicer.sha256)
                putJsonArray("arguments") { report.slicer.arguments.forEach { add(it) } }
                put("exitCode", report.slicer.exitCode)
            }
            put("generator", report.generator)
            putJsonArray("checks") {
                for (check in report.checks) {
                    addJsonObject {
                        put("id", check.id)
                        put("status", check.status.id)
                        put("detail", check.detail)
                    }
                }
            }
            putJsonArray("notCovered") { PRINT_JOB_NOT_COVERED.forEach { add(it) } }
            put("notice", PRINT_JOB_NOTICE)
        }
    return PRETTY_JSON.encodeToString(JsonObject.serializer(), document) + "\n"
}

private fun kotlinx.serialization.json.JsonObjectBuilder.putAxis(
    name: String,
    range: AxisRange,
) {
    putJsonObject(name) {
        put("min", range.min)
        put("max", range.max)
    }
}

/** A hostile document can be nested deeply although it is small. */
internal fun parseJsonObject(bytes: ByteArray): JsonObject? =
    try {
        Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)) as? JsonObject
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        null
    }

private class BadReport : RuntimeException()

private fun JsonObject.obj(key: String): JsonObject = this[key] as? JsonObject ?: throw BadReport()

private fun JsonObject.array(key: String): JsonArray = this[key] as? JsonArray ?: throw BadReport()

internal fun JsonObject.jsonString(key: String): String? =
    (this[key] as? JsonPrimitive)
        ?.takeIf {
            it.isString
        }?.content

private fun JsonObject.required(key: String): String = jsonString(key) ?: throw BadReport()

private fun JsonObject.double(key: String): Double =
    (this[key] as? JsonPrimitive)
        ?.takeIf { !it.isString }
        ?.content
        ?.toDoubleOrNull()
        ?.takeIf { it.isFinite() } ?: throw BadReport()

private fun JsonObject.axis(key: String): AxisRange {
    val axis = obj(key)
    return AxisRange(axis.double("min"), axis.double("max"))
}

/** The report, or `null` unless [bytes] are exactly the canonical form of what they say. */
internal fun parsePrintJobReport(bytes: ByteArray): PrintJobReport? {
    val root = parseJsonObject(bytes) ?: return null
    val report =
        try {
            val limits = root.obj("limits")
            val slicer = root.obj("slicer")
            PrintJobReport(
                kstepVersion = root.required("kstepVersion"),
                verdict = PrintVerdict.entries.firstOrNull { it.id == root.required("verdict") } ?: throw BadReport(),
                limits =
                    PrintLimits(
                        limits.axis("x"),
                        limits.axis("y"),
                        limits.axis("z"),
                        limits.double("maxNozzle"),
                        limits.double("maxBed"),
                    ),
                files =
                    root.obj("files").let { files -> files.keys.associateWith { files.required(it) } },
                inputs =
                    root.array("inputs").map {
                        val input = it as? JsonObject ?: throw BadReport()
                        input.required("path") to input.required("sha256")
                    },
                slicer =
                    SlicerInfo(
                        slicer.required("name"),
                        slicer.required("sha256"),
                        slicer.array("arguments").map {
                            (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw BadReport()
                        },
                        slicer.double("exitCode").toInt(),
                    ),
                generator = if (root["generator"] is JsonNull) null else root.required("generator"),
                checks =
                    root.array("checks").map {
                        val check = it as? JsonObject ?: throw BadReport()
                        PrintCheck(
                            check.required("id"),
                            CheckStatus.entries.firstOrNull { s -> s.id == check.required("status") }
                                ?: throw BadReport(),
                            check.required("detail"),
                        )
                    },
            )
        } catch (_: BadReport) {
            return null
        }
    return report.takeIf { printJobReportJson(it).toByteArray(Charsets.UTF_8).contentEquals(bytes) }
}
