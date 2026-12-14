package dev.kstep.desktop.mcp

import dev.kstep.desktop.pick.ContourCheck
import dev.kstep.desktop.pick.ContourRules
import dev.kstep.desktop.pick.SectionFrame
import dev.kstep.desktop.pick.SectionKeep
import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.contourPlaneAxes
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

private const val MAX_UNCAPPED = 50
private const val AXES = 3
private val AXIS_NAMES = listOf("x", "y", "z")

/** The section view as the window has it now (ADR-0155). [uncapped] are part names, cleaned only on the way out. */
class McpSectionStatus(
    val state: SectionState,
    /** The box of the shown model, or `null` without one. */
    val frame: SectionFrame?,
    val computing: Boolean,
    val uncapped: List<String>,
)

/** The contour of the section view; [pointsWorld] are the model coordinates along the two axes of [plane]. */
data class McpContourView(
    val axis: String,
    val plane: List<String>,
    val pointsPercent: List<List<Double>>,
    val pointsWorld: List<List<Double>>?,
    val areaPercent: Double,
) {
    fun json(): JsonObject =
        buildJsonObject {
            put("axis", axis)
            put("plane", buildJsonArray { plane.forEach { add(JsonPrimitive(it)) } })
            put("pointsPercent", pairs(pointsPercent))
            put("pointsWorld", pointsWorld?.let(::pairs) ?: JsonNull)
            put("areaPercent", McpJson.num(areaPercent))
        }

    private fun pairs(values: List<List<Double>>): JsonElement =
        buildJsonArray { values.forEach { p -> add(buildJsonArray { p.forEach { add(McpJson.num(it)) } }) } }
}

/** What `get_view` and `set_section` report about the section; only values, so snapshots compare by content. */
data class McpSectionView(
    val mode: String,
    val positionPercent: Double,
    val keep: String,
    /** Model coordinate of the cutting plane, `null` without a plane or a model. */
    val worldCoordinate: Double?,
    val boxMinPercent: List<Double>,
    val boxMaxPercent: List<Double>,
    val boxMinWorld: List<Double>?,
    val boxMaxWorld: List<Double>?,
    val status: String,
    val uncapped: List<String>,
    val uncappedCount: Int,
    /** Only in contour mode. */
    val contour: McpContourView? = null,
) {
    /** The settings only: `positionPercent` and `keep`, plus the world coordinate or the box. */
    fun settings(): JsonObject =
        buildJsonObject {
            put("mode", mode)
            put("positionPercent", McpJson.num(positionPercent))
            put("keep", keep)
            if (contour != null) {
                put("contour", contour.json())
            } else if (mode == "box") {
                put(
                    "box",
                    buildJsonObject {
                        put("minPercent", numbers(boxMinPercent))
                        put("maxPercent", numbers(boxMaxPercent))
                        put("minWorld", numbers(boxMinWorld))
                        put("maxWorld", numbers(boxMaxWorld))
                    },
                )
            } else {
                put("worldCoordinate", worldCoordinate?.let(McpJson::num) ?: JsonNull)
            }
        }

    /** The whole object of `get_view`. */
    fun json(): JsonObject =
        JsonObject(
            settings() +
                mapOf(
                    "status" to JsonPrimitive(status),
                    "uncapped" to buildJsonArray { uncapped.forEach { add(JsonPrimitive(it)) } },
                    "uncappedCount" to JsonPrimitive(uncappedCount),
                ),
        )

    private fun numbers(values: List<Double>?): JsonElement =
        if (values == null) JsonNull else buildJsonArray { values.forEach { add(McpJson.num(it)) } }

    companion object {
        val EMPTY = of(McpSectionStatus(SectionState.OFF, null, false, emptyList()))

        fun of(status: McpSectionStatus): McpSectionView {
            val s = status.state
            val frame = status.frame
            val plane = s.mode == SectionMode.X || s.mode == SectionMode.Y || s.mode == SectionMode.Z
            val box = s.mode == SectionMode.Box && frame != null
            return McpSectionView(
                mode = s.mode.name.lowercase(),
                positionPercent = s.positionPercent,
                keep =
                    if (s.mode == SectionMode.Contour) {
                        s.contourKeep.name.lowercase()
                    } else if (s.keep == SectionKeep.Below) {
                        "below"
                    } else {
                        "above"
                    },
                worldCoordinate =
                    if (plane && frame != null) {
                        frame.world(s.mode.ordinal - SectionMode.X.ordinal, s.positionPercent)
                    } else {
                        null
                    },
                boxMinPercent = s.boxMinPercent.toList(),
                boxMaxPercent = s.boxMaxPercent.toList(),
                boxMinWorld = if (box) List(AXES) { frame!!.world(it, s.boxMinPercent[it]) } else null,
                boxMaxWorld = if (box) List(AXES) { frame!!.world(it, s.boxMaxPercent[it]) } else null,
                status = if (status.computing) "computing" else "ready",
                uncapped =
                    status.uncapped.take(MAX_UNCAPPED).map {
                        McpJson.clip(McpJson.clean(it), McpJson.NAME_MAX)
                    },
                uncappedCount = status.uncapped.size,
                contour = if (s.mode == SectionMode.Contour) contourOf(s, frame) else null,
            )
        }

        private fun contourOf(
            s: SectionState,
            frame: SectionFrame?,
        ): McpContourView {
            val (u, v) = contourPlaneAxes(s.contourAxis)
            val points = List(s.contourPointCount) { listOf(s.contourPoints[it * 2], s.contourPoints[it * 2 + 1]) }
            return McpContourView(
                axis = AXIS_NAMES[s.contourAxis],
                plane = listOf(AXIS_NAMES[u], AXIS_NAMES[v]),
                pointsPercent = points,
                pointsWorld = frame?.let { f -> points.map { listOf(f.world(u, it[0]), f.world(v, it[1])) } },
                areaPercent = (ContourRules.validate(s.contourPoints) as? ContourCheck.Ok)?.areaPercent ?: 0.0,
            )
        }
    }
}
