package dev.kstep.desktop.mcp

import dev.kstep.desktop.model.PartTable
import dev.kstep.desktop.pick.AssemblyTree
import dev.kstep.desktop.pick.SelectionState
import dev.kstep.desktop.pick.VisibilityScene
import dev.kstep.desktop.pick.VisibilityState
import dev.kstep.desktop.run.DesktopError
import dev.kstep.desktop.run.Severity
import dev.kstep.viewer.camera.ViewPreset
import dev.kstep.viewer.camera.ViewerCameraState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.math.abs

/**
 * The problems of the last run as the error bar shows them (ADR-0096). [errors] are the run's own positions, not
 * moved anchors. [bufferText] is the text the run was started on when that was an unsaved buffer.
 */
class McpRunReport(
    val errors: List<DesktopError>,
    val severity: Severity,
    val origin: PreviewKind?,
    val bufferText: String?,
)

/**
 * The model the window shows. Holds only references to immutable objects, so publishing it costs nothing; the work
 * (JSON, masks) is done by the tool call in the HTTP thread (ADR-0096 D2).
 */
class McpScene(
    val parts: PartTable,
    val tree: AssemblyTree?,
    val generation: Long,
) {
    /** The stable keys of the parts; built on first use, once per model. */
    val visibilityScene: VisibilityScene by lazy { VisibilityScene.of(parts, tree) }
}

/** The camera of the preview as numbers, compared by value (ADR-0157). */
data class McpCameraView(
    val azimuthDeg: Double,
    val elevationDeg: Double,
    val zoom: Double,
    val panX: Double,
    val panY: Double,
) {
    /** The name of the preset with this pose, or `null`. */
    fun presetName(): String? =
        ViewPreset.entries
            .firstOrNull {
                val turn = abs(azimuthDeg - it.azimuthDeg) % FULL_TURN
                minOf(turn, FULL_TURN - turn) < SAME_ANGLE && abs(elevationDeg - it.elevationDeg) < SAME_ANGLE
            }?.name
            ?.lowercase()

    fun json(): JsonObject =
        buildJsonObject {
            put("azimuthDeg", McpJson.num(azimuthDeg))
            put("elevationDeg", McpJson.num(elevationDeg))
            put("zoom", McpJson.num(zoom))
            put("panX", McpJson.num(panX))
            put("panY", McpJson.num(panY))
            put("view", presetName()?.let { JsonPrimitive(it) } ?: JsonNull)
        }

    companion object {
        private const val FULL_TURN = 360.0
        private const val SAME_ANGLE = 1e-6

        fun of(state: ViewerCameraState): McpCameraView =
            McpCameraView(
                state.camera.azimuthDeg,
                state.camera.elevationDeg,
                state.zoom,
                state.panX,
                state.panY,
            )

        val HOME = of(ViewerCameraState.HOME)
    }
}

/** The settings of the view an agent can read. */
data class McpViewSettings(
    val softWrap: Boolean = false,
    val previewUnsaved: Boolean = false,
    val treePanel: Boolean = false,
)

/** Everything of the view that changes a snapshot: selection (no hover), visibility, settings. */
data class McpViewInput(
    val selection: SelectionState?,
    val visibility: VisibilityState,
    val settings: McpViewSettings,
    val section: McpSectionView = McpSectionView.EMPTY,
    /** The effective step of the exploded view and why it is disabled, or `null` (ADR-0157). */
    val explodeStep: Int = 0,
    val explodeReason: String? = null,
) {
    companion object {
        val EMPTY = McpViewInput(null, VisibilityState(), McpViewSettings())

        /** Hover, tree hover and the range anchor are dropped, so moving the pointer changes nothing. */
        fun of(
            selection: SelectionState,
            visibility: VisibilityState,
            softWrap: Boolean,
            previewUnsaved: Boolean,
            section: McpSectionView = McpSectionView.EMPTY,
            treePanel: Boolean = false,
            explodeStep: Int = 0,
            explodeReason: String? = null,
        ): McpViewInput =
            McpViewInput(
                selection =
                    if (selection.selected == null && selection.selectedGroup == null) {
                        null
                    } else {
                        selection.copy(hovered = null, treeHover = null, anchor = null)
                    },
                visibility = visibility,
                settings = McpViewSettings(softWrap, previewUnsaved, treePanel),
                section = section,
                explodeStep = explodeStep,
                explodeReason = explodeReason,
            )
    }
}
