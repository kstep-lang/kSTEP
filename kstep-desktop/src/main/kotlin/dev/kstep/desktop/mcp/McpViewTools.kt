package dev.kstep.desktop.mcp

import dev.kstep.desktop.pick.EXPLODE_PERCENT_PER_STEP
import dev.kstep.desktop.pick.EXPLODE_STEPS
import dev.kstep.render.mesh.Camera
import dev.kstep.viewer.camera.CameraInteraction
import dev.kstep.viewer.camera.ViewPreset
import dev.kstep.viewer.camera.ViewerCameraState
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The view control tools of ADR-0157: camera, exploded view and two view toggles. Display only; model, script and files
 * are untouched. Permission, rate limit and the order "check first, change last" are as in [McpActionTools].
 */
internal object McpViewTools {
    private const val MAX_ANGLE = 360.0
    private const val MAX_ELEVATION = 90.0
    private const val MAX_FACTOR = 20.0
    private val VIEWS = listOf("home", "fit") + ViewPreset.entries.map { it.name.lowercase() }
    private val ON_OFF = listOf("on", "off")
    private val POSE_ARGS = listOf("azimuthDeg", "elevationDeg", "rotateAzimuthDeg", "rotateElevationDeg")
    private val FRAME_ARGS = listOf("zoom", "zoomFactor", "panX", "panY")

    private fun number(
        name: String,
        description: String,
        min: Double,
        max: Double,
    ) = NumberArg(name, description, false, min, max, "$name must be ${text(min)}..${text(max)}")

    private fun text(v: Double): String = if (v == Math.rint(v)) v.toLong().toString() else v.toString()

    fun definitions(): List<McpToolDef> =
        listOf(
            McpToolDef(
                name = "kstep_desktop_set_camera",
                description =
                    McpActionTools.PREFIX + "Moves the camera of the preview, for display only; selection, model and " +
                        "script are unchanged. view: home (like the H key), fit (refit, keep the pose) or a preset " +
                        "(Z is up, front looks from -Y, top and bottom are 89 degrees). Absolute values, rotate... " +
                        "and zoomFactor are applied after the preset. The fit scale is that of the isometric pose, " +
                        "so another pose may reach past the window: zoom out then. The exploded view changes the " +
                        "picture but not the camera: use fit after it.",
                args =
                    McpArgSpec(
                        listOf(
                            McpArg.EnumArg("view", "A named view.", false, VIEWS),
                            number("azimuthDeg", "Direction around Z in degrees.", -MAX_ANGLE, MAX_ANGLE),
                            number(
                                "elevationDeg",
                                "Height above the XY plane in degrees, limited to -89..89.",
                                -MAX_ELEVATION,
                                MAX_ELEVATION,
                            ),
                            number(
                                "zoom",
                                "Zoom factor on the fitted scale.",
                                CameraInteraction.MIN_ZOOM,
                                CameraInteraction.MAX_ZOOM,
                            ),
                            number(
                                "panX",
                                "Shift to the right as a fraction of the window width.",
                                -CameraInteraction.MAX_PAN_FRACTION,
                                CameraInteraction.MAX_PAN_FRACTION,
                            ),
                            number(
                                "panY",
                                "Shift downwards as a fraction of the window height.",
                                -CameraInteraction.MAX_PAN_FRACTION,
                                CameraInteraction.MAX_PAN_FRACTION,
                            ),
                            number("rotateAzimuthDeg", "Turn around Z by this many degrees.", -MAX_ANGLE, MAX_ANGLE),
                            number("rotateElevationDeg", "Tilt by this many degrees.", -MAX_ANGLE, MAX_ANGLE),
                            number(
                                "zoomFactor",
                                "Multiply the zoom by this.",
                                CameraInteraction.MIN_ZOOM,
                                MAX_FACTOR,
                            ),
                        ),
                        crossCheck = ::cameraArgsFit,
                    ),
                acting = true,
                actingCall = ::setCamera,
            ),
            McpToolDef(
                name = "kstep_desktop_set_explode",
                description =
                    McpActionTools.PREFIX + "Sets the exploded view of the preview, 0 to 100 percent in steps of 5, " +
                        "for display only. The camera does not move (set_camera view fit refits). Fails with " +
                        "NOT_AVAILABLE when the model cannot be exploded.",
                args =
                    McpArgSpec(
                        listOf(
                            McpArg.IntArg(
                                "percent",
                                "How far the parts are pulled apart.",
                                true,
                                0,
                                EXPLODE_STEPS * EXPLODE_PERCENT_PER_STEP,
                                null,
                                multipleOf = EXPLODE_PERCENT_PER_STEP,
                                invalidReason = "percent must be 0..100 in steps of 5",
                            ),
                        ),
                    ),
                acting = true,
                actingCall = ::setExplode,
            ),
            McpToolDef(
                name = "kstep_desktop_set_view_options",
                description =
                    McpActionTools.PREFIX + "Switches soft wrap of the editor and the assembly tree panel on or off. " +
                        "Soft wrap is a stored setting, like the View menu entry. Give at least one. The camera does " +
                        "not move.",
                args =
                    McpArgSpec(
                        listOf(
                            McpArg.EnumArg("softWrap", "Wrap long lines in the editor.", false, ON_OFF),
                            McpArg.EnumArg("treePanel", "Show the assembly tree panel.", false, ON_OFF),
                        ),
                        crossCheck = { it.has("softWrap") || it.has("treePanel") },
                    ),
                acting = true,
                actingCall = ::setViewOptions,
            ),
        )

    // ---- set_camera ---------------------------------------------------------------------------------------------

    private fun cameraArgsFit(a: McpParsedArgs): Boolean {
        val view = a.string("view")
        val reframes = view == "home" || view == "fit"
        return (view != null || (POSE_ARGS + FRAME_ARGS).any(a::has)) &&
            !(a.has("azimuthDeg") && a.has("rotateAzimuthDeg")) &&
            !(a.has("elevationDeg") && a.has("rotateElevationDeg")) &&
            !(a.has("zoom") && a.has("zoomFactor")) &&
            !(reframes && FRAME_ARGS.any(a::has)) &&
            !(view == "home" && POSE_ARGS.any(a::has))
    }

    /** The camera [a] asks for, starting at [current]: preset, then absolute values, then relative ones. */
    private class Target(
        val camera: ViewerCameraState,
        val clamped: Boolean,
    )

    private fun target(
        a: McpParsedArgs,
        current: ViewerCameraState,
    ): Target {
        val preset = ViewPreset.entries.firstOrNull { it.name.lowercase() == a.string("view") }
        val based = if (preset != null) CameraInteraction.preset(preset, current) else current
        val absAzimuth = a.double("azimuthDeg")
        val absElevation = a.double("elevationDeg")
        val turn = a.double("rotateAzimuthDeg")
        val tilt = a.double("rotateElevationDeg")
        val azimuth = (absAzimuth ?: based.camera.azimuthDeg) + (turn ?: 0.0)
        val elevation = (absElevation ?: based.camera.elevationDeg) + (tilt ?: 0.0)
        // an untouched pose keeps its instance, so the exact home pose stays the exact home pose
        val pose =
            if (absAzimuth == null && absElevation == null && turn == null && tilt == null) {
                based.camera
            } else {
                Camera.of(azimuth, elevation)
            }
        val zoom = (a.double("zoom") ?: based.zoom) * (a.double("zoomFactor") ?: 1.0)
        val wanted =
            based.copy(
                camera = pose,
                zoom = zoom,
                panX = a.double("panX") ?: based.panX,
                panY = a.double("panY") ?: based.panY,
            )
        val result = CameraInteraction.clamped(wanted)
        val limited =
            result.zoom != wanted.zoom ||
                result.panX != wanted.panX ||
                result.panY != wanted.panY ||
                Camera.of(azimuth, elevation).elevationDeg != elevation
        return Target(result, limited)
    }

    private fun setCamera(
        a: McpParsedArgs,
        ctx: McpActionContext,
    ): JsonObject {
        val view = a.string("view")
        val port = McpActionTools.portOf(ctx)

        class Done(
            val changed: Boolean,
            val clamped: Boolean,
            val camera: ViewerCameraState,
            val text: String?,
        )
        val done =
            ctx.host.bridge.onUiMutating {
                McpActionTools.recheck(ctx)
                port.viewerUnavailableReason()?.let { throw McpToolException(McpToolCodes.NOT_AVAILABLE, it) }
                val editorText = port.editor().text
                val before = port.camera()
                if (view == "home") {
                    port.fitView(true)
                    Done(true, false, port.camera(), editorText)
                } else {
                    val next = target(a, before)
                    val moved = next.camera != before
                    if (moved) port.setCamera(next.camera)
                    if (view == "fit") port.fitView(false)
                    Done(moved || view == "fit", next.clamped, port.camera(), editorText)
                }
            }
        return buildJsonObject {
            put("changed", done.changed)
            put("camera", McpCameraView.of(done.camera).json())
            put("clamped", done.clamped)
            put("revision", revision(done.text))
        }
    }

    private fun revision(text: String?) = text?.let { JsonPrimitive(McpAgentText.revisionOf(it)) } ?: JsonNull

    // ---- set_explode --------------------------------------------------------------------------------------------

    private fun setExplode(
        a: McpParsedArgs,
        ctx: McpActionContext,
    ): JsonObject {
        val percent = a.int("percent") ?: throw McpToolException(McpToolCodes.INVALID_ARGUMENTS)
        val step = percent / EXPLODE_PERCENT_PER_STEP
        val port = McpActionTools.portOf(ctx)
        val (changed, text) =
            ctx.host.bridge.onUiMutating {
                McpActionTools.recheck(ctx)
                val editorText = port.editor().text
                val status = port.explode()
                if (!status.modelShown) throw McpActionTools.noModel(emptyList())
                val reason = status.disabledReason
                if (reason != null && step > 0) throw McpToolException(McpToolCodes.NOT_AVAILABLE, reason)
                val changed = status.step != step
                if (changed) port.setExplode(step)
                changed to editorText
            }
        return buildJsonObject {
            put("changed", changed)
            put("percent", percent)
            put("revision", revision(text))
        }
    }

    // ---- set_view_options ---------------------------------------------------------------------------------------

    private fun setViewOptions(
        a: McpParsedArgs,
        ctx: McpActionContext,
    ): JsonObject {
        val softWrap = a.string("softWrap")?.let { it == "on" }
        val treePanel = a.string("treePanel")?.let { it == "on" }
        val port = McpActionTools.portOf(ctx)

        class Done(
            val changed: Boolean,
            val options: McpViewOptions,
            val text: String?,
        )
        val done =
            ctx.host.bridge.onUiMutating {
                McpActionTools.recheck(ctx)
                val editorText = port.editor().text
                val current = port.viewOptions()
                if (treePanel != null && !current.treeAvailable) {
                    throw McpToolException(McpToolCodes.NOT_AVAILABLE, "the model has no assembly tree")
                }
                val wrapChange = softWrap?.takeIf { it != current.softWrap }
                val treeChange = treePanel?.takeIf { it != current.treePanel }
                val changed = wrapChange != null || treeChange != null
                if (changed) port.setViewOptions(wrapChange, treeChange)
                val next =
                    current.copy(
                        softWrap = softWrap ?: current.softWrap,
                        treePanel = treePanel ?: current.treePanel,
                    )
                Done(changed, next, editorText)
            }
        return buildJsonObject {
            put("changed", done.changed)
            put("softWrap", done.options.softWrap)
            put("treePanel", done.options.treePanel)
            put("revision", revision(done.text))
        }
    }
}
