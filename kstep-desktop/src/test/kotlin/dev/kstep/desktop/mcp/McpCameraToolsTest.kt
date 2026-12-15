package dev.kstep.desktop.mcp

import dev.kstep.render.mesh.Camera
import dev.kstep.viewer.camera.ViewerCameraState
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.time.Duration.Companion.seconds

private const val CAMERA = "kstep_desktop_set_camera"

private val JsonObject.camera: JsonObject get() = body.getValue("camera").jsonObject

private fun JsonObject.number(k: String) = getValue(k).jsonPrimitive.double

private fun JsonObject.flag(k: String) = getValue(k).jsonPrimitive.boolean

private val moved = ViewerCameraState(Camera.of(10.0, 10.0), 2.0, 0.1, -0.2)

/** `set_camera` (ADR-0157). */
class McpCameraToolsTest :
    StringSpec({
        "every preset sets its angles and keeps zoom and pan".config(timeout = 60.seconds) {
            val expected =
                mapOf(
                    "iso" to (45.0 to Camera.ISOMETRIC.elevationDeg),
                    "front" to (270.0 to 0.0),
                    "back" to (90.0 to 0.0),
                    "right" to (0.0 to 0.0),
                    "left" to (180.0 to 0.0),
                    "top" to (270.0 to 89.0),
                    "bottom" to (270.0 to -89.0),
                )
            withRig(FakePort().also { it.cameraState = moved }) { rig ->
                for ((view, pose) in expected) {
                    val r = rig.call(CAMERA, """{"view":"$view"}""")
                    r.isError shouldBe false
                    r.camera.number("azimuthDeg") shouldBe (pose.first plusOrMinus 1e-9)
                    r.camera.number("elevationDeg") shouldBe (pose.second plusOrMinus 1e-9)
                    r.camera.number("zoom") shouldBe 2.0
                    r.camera.number("panX") shouldBe 0.1
                    r.camera.number("panY") shouldBe -0.2
                    r.camera
                        .getValue("view")
                        .jsonPrimitive.content shouldBe view
                    r.body.flag("clamped") shouldBe false
                }
                rig.port.fitCalls.shouldBeEmpty()
            }
        }

        "a preset, absolute and relative values are applied in that order".config(timeout = 60.seconds) {
            withRig { rig ->
                val r = rig.call(CAMERA, """{"view":"front","azimuthDeg":350,"rotateElevationDeg":15,"zoom":3}""")
                r.camera.number("azimuthDeg") shouldBe 350.0
                r.camera.number("elevationDeg") shouldBe 15.0
                r.camera.getValue("view") shouldBe JsonNull
                val turned = rig.call(CAMERA, """{"rotateAzimuthDeg":20,"zoomFactor":2,"panX":0.25}""")
                turned.camera.number("azimuthDeg") shouldBe (10.0 plusOrMinus 1e-9)
                turned.camera.number("zoom") shouldBe 6.0
                turned.camera.number("panX") shouldBe 0.25
            }
        }

        "limits are applied and reported".config(timeout = 60.seconds) {
            withRig { rig ->
                val up = rig.call(CAMERA, """{"elevationDeg":90}""")
                up.camera.number("elevationDeg") shouldBe 89.0
                up.body.flag("clamped") shouldBe true
                val zoomed = rig.call(CAMERA, """{"zoomFactor":20}""")
                zoomed.camera.number("zoom") shouldBe 20.0
                zoomed.body.flag("clamped") shouldBe false
                val more = rig.call(CAMERA, """{"zoomFactor":20}""")
                more.camera.number("zoom") shouldBe 50.0
                more.body.flag("clamped") shouldBe true
            }
        }

        "bad or contradicting arguments change nothing".config(timeout = 60.seconds) {
            withRig { rig ->
                val bad =
                    listOf(
                        "{}",
                        """{"zoom":0.01}""",
                        """{"panX":0.6}""",
                        """{"panY":-0.6}""",
                        """{"elevationDeg":91}""",
                        """{"azimuthDeg":"10"}""",
                        """{"zoomFactor":21}""",
                        """{"view":"side"}""",
                        """{"view":"home","zoom":2}""",
                        """{"view":"home","azimuthDeg":2}""",
                        """{"view":"fit","panX":0}""",
                        """{"azimuthDeg":1,"rotateAzimuthDeg":1}""",
                        """{"elevationDeg":1,"rotateElevationDeg":1}""",
                        """{"zoom":1,"zoomFactor":1}""",
                    )
                for (args in bad) {
                    val r = rig.call(CAMERA, args)
                    r.code shouldBe "INVALID_ARGUMENTS"
                }
                rig.port.cameraSets shouldBe 0
                rig.port.fitCalls.shouldBeEmpty()
            }
        }

        "fit keeps the pose, home resets it".config(timeout = 60.seconds) {
            withRig(FakePort().also { it.cameraState = moved }) { rig ->
                val fit = rig.call(CAMERA, """{"view":"fit"}""")
                fit.camera.number("azimuthDeg") shouldBe 10.0
                fit.camera.number("zoom") shouldBe 1.0
                fit.camera.number("panX") shouldBe 0.0
                val home = rig.call(CAMERA, """{"view":"home"}""")
                home.camera
                    .getValue("view")
                    .jsonPrimitive.content shouldBe "iso"
                rig.port.fitCalls shouldBe listOf(false, true)
                rig.port.cameraState shouldBe ViewerCameraState.HOME
            }
        }

        "the camera it already has is not set again".config(timeout = 60.seconds) {
            withRig { rig ->
                val r = rig.call(CAMERA, """{"view":"iso","zoom":1}""")
                r.body.flag("changed") shouldBe false
                rig.port.cameraSets shouldBe 0
            }
        }

        "without anything to show it is not available".config(timeout = 60.seconds) {
            withRig(FakePort().also { it.homeReason = "No geometry is shown" }) { rig ->
                val r = rig.call(CAMERA, """{"view":"home"}""")
                r.code shouldBe "NOT_AVAILABLE"
                r.body
                    .getValue("reason")
                    .jsonPrimitive.content shouldBe "No geometry is shown"
                rig.port.fitCalls.shouldBeEmpty()
                rig.port.cameraSets shouldBe 0
            }
        }

        "without the permission nothing moves, also when it is switched off meanwhile".config(timeout = 60.seconds) {
            withRig(allow = false) { rig ->
                rig.call(CAMERA, """{"view":"top"}""").code shouldBe "ACTIONS_DISABLED"
                rig.port.cameraSets shouldBe 0
            }
            val port = FakePort()
            val rig = ActionRig(port, allow = true)
            try {
                val registry =
                    McpToolRegistry(
                        rig.fakeHost,
                        actions = McpActionContext(rig.actionHost, permissionOnce(), { rig.now }),
                    )
                val args = JsonObject(mapOf("view" to JsonPrimitive("top")))
                registry.call(CAMERA, args, McpProtocol.STRUCTURED_VERSION).code shouldBe "ACTIONS_DISABLED"
                port.cameraSets shouldBe 0
            } finally {
                rig.close()
            }
        }
    })

/** Allowed at the first question only: the switch goes off between the check and the change. */
internal fun permissionOnce(): () -> Boolean {
    var asked = 0
    return { asked++ == 0 }
}
