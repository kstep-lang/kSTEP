package dev.kstep.viewer.camera

import dev.kstep.render.mesh.Camera
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.doubles.plusOrMinus
import io.kotest.matchers.shouldBe
import kotlin.time.Duration.Companion.seconds

private const val TOLERANCE = 1e-9
private const val CW = 800.0
private const val CH = 600.0

/** Shorthand for [CameraInteraction.onPan] with this file's fixed [CW]/[CH] canvas size, so the
 *  pan test bodies below stay within ktlint's line-length limit without losing the named-argument
 *  clarity at each call site. */
private fun pan(
    state: ViewerCameraState,
    dx: Float,
    dy: Float,
    width: Double = CW,
    height: Double = CH,
): ViewerCameraState = CameraInteraction.onPan(state, dx, dy, width, height)

/**
 * No `androidx.compose.*` import in this file -- [CameraInteraction] is deliberately
 * Compose-free, so these are plain unit tests, no window/scene needed (contrast
 * `ViewerCanvasCameraRenderTest`, which drives the actual Compose draw phase).
 */
class CameraInteractionTest :
    StringSpec({
        "a rightward drag from HOME decreases azimuth" {
            val next = CameraInteraction.onDrag(ViewerCameraState.HOME, dx = 100f, dy = 0f)
            // 45.0 - 50.0 = -5.0, wrapped by Camera.of into [0, 360) -> 355.0.
            next.camera.azimuthDeg shouldBe (355.0 plusOrMinus TOLERANCE)
            next.camera.elevationDeg shouldBe (Camera.ISOMETRIC.elevationDeg plusOrMinus TOLERANCE)
        }

        "a large downward drag clamps elevation at the +89 bound" {
            val next = CameraInteraction.onDrag(ViewerCameraState.HOME, dx = 0f, dy = 10_000f)
            next.camera.elevationDeg shouldBe (89.0 plusOrMinus TOLERANCE)
        }

        "a large upward drag clamps elevation at the -89 bound" {
            val next = CameraInteraction.onDrag(ViewerCameraState.HOME, dx = 0f, dy = -10_000f)
            next.camera.elevationDeg shouldBe (-89.0 plusOrMinus TOLERANCE)
        }

        "ten thousand successive small downward drags clamp exactly at +89 with no overshoot or NaN" {
            var state = ViewerCameraState.HOME
            repeat(10_000) { state = CameraInteraction.onDrag(state, dx = 0f, dy = 1f) }
            state.camera.elevationDeg shouldBe (89.0 plusOrMinus TOLERANCE)
            state.camera.elevationDeg.isNaN() shouldBe false
        }

        "azimuth stays within [0, 360) across many drags in one direction" {
            var state = ViewerCameraState.HOME
            repeat(2_000) {
                state = CameraInteraction.onDrag(state, dx = 137f, dy = 0f)
                (state.camera.azimuthDeg >= 0.0 && state.camera.azimuthDeg < 360.0) shouldBe true
            }
        }

        "azimuth stays within [0, 360) across many drags in the opposite direction" {
            var state = ViewerCameraState.HOME
            repeat(2_000) {
                state = CameraInteraction.onDrag(state, dx = -137f, dy = 0f)
                (state.camera.azimuthDeg >= 0.0 && state.camera.azimuthDeg < 360.0) shouldBe true
            }
        }

        "a NaN drag delta leaves the state exactly unchanged" {
            val start = ViewerCameraState.HOME
            CameraInteraction.onDrag(start, dx = Float.NaN, dy = 0f) shouldBe start
            CameraInteraction.onDrag(start, dx = 0f, dy = Float.NaN) shouldBe start
        }

        "an infinite drag delta leaves the state exactly unchanged" {
            val start = ViewerCameraState.HOME
            CameraInteraction.onDrag(start, dx = Float.POSITIVE_INFINITY, dy = 0f) shouldBe start
            CameraInteraction.onDrag(start, dx = 0f, dy = Float.NEGATIVE_INFINITY) shouldBe start
        }

        "ten scroll-in notches multiply zoom by 1.1^10" {
            var state = ViewerCameraState.HOME
            repeat(10) { state = CameraInteraction.onScroll(state, scrollDeltaY = -1f) }
            state.zoom shouldBe (Math.pow(1.1, 10.0) plusOrMinus 1e-6)
        }

        "many zoom-in events clamp at MAX_ZOOM, never reach Infinity" {
            var state = ViewerCameraState.HOME
            repeat(500) { state = CameraInteraction.onScroll(state, scrollDeltaY = -1f) }
            state.zoom shouldBe (50.0 plusOrMinus 1e-6)
            state.zoom.isInfinite() shouldBe false
        }

        "many zoom-out events clamp at MIN_ZOOM, never reach zero or negative" {
            var state = ViewerCameraState.HOME
            repeat(500) { state = CameraInteraction.onScroll(state, scrollDeltaY = 1f) }
            state.zoom shouldBe (0.05 plusOrMinus 1e-6)
            (state.zoom > 0.0) shouldBe true
        }

        "a single scroll event with an extreme delta is capped by MAX_NOTCHES_PER_EVENT, not left to overflow" {
            val next = CameraInteraction.onScroll(ViewerCameraState.HOME, scrollDeltaY = -100_000f)
            next.zoom shouldBe (Math.pow(1.1, 10.0) plusOrMinus 1e-6)
            next.zoom.isInfinite() shouldBe false
        }

        "a NaN scroll delta leaves the state exactly unchanged" {
            val start = ViewerCameraState.HOME
            CameraInteraction.onScroll(start, scrollDeltaY = Float.NaN) shouldBe start
        }

        "an infinite scroll delta leaves the state exactly unchanged" {
            val start = ViewerCameraState.HOME
            CameraInteraction.onScroll(start, scrollDeltaY = Float.POSITIVE_INFINITY) shouldBe start
            CameraInteraction.onScroll(start, scrollDeltaY = Float.NEGATIVE_INFINITY) shouldBe start
        }

        "reset returns exactly HOME" {
            CameraInteraction.reset() shouldBe ViewerCameraState.HOME
        }

        "reset after arbitrary drag/scroll returns exactly to HOME" {
            var state = ViewerCameraState.HOME
            state = CameraInteraction.onDrag(state, dx = 250f, dy = -80f)
            state = CameraInteraction.onScroll(state, scrollDeltaY = -3f)
            CameraInteraction.reset() shouldBe ViewerCameraState.HOME
        }

        "a rightward pan from HOME increases panX by dx / (canvasWidth * zoom)" {
            val next = pan(ViewerCameraState.HOME, dx = 80f, dy = 0f)
            next.panX shouldBe (80.0 / CW plusOrMinus TOLERANCE)
            next.panY shouldBe (0.0 plusOrMinus TOLERANCE)
            // Orbit/zoom must stay untouched by a pan.
            next.camera shouldBe ViewerCameraState.HOME.camera
            next.zoom shouldBe ViewerCameraState.HOME.zoom
        }

        "pan accumulates across multiple events" {
            var state = ViewerCameraState.HOME
            state = pan(state, dx = 40f, dy = 20f)
            state = pan(state, dx = 40f, dy = 20f)
            state.panX shouldBe (80.0 / CW plusOrMinus TOLERANCE)
            state.panY shouldBe (40.0 / CH plusOrMinus TOLERANCE)
        }

        "pan is clamped at exactly +0.5 and -0.5, never overshoots" {
            var state = ViewerCameraState.HOME
            repeat(1_000) { state = pan(state, dx = 10_000f, dy = 10_000f) }
            state.panX shouldBe (0.5 plusOrMinus TOLERANCE)
            state.panY shouldBe (0.5 plusOrMinus TOLERANCE)

            var negative = ViewerCameraState.HOME
            repeat(1_000) { negative = pan(negative, dx = -10_000f, dy = -10_000f) }
            negative.panX shouldBe (-0.5 plusOrMinus TOLERANCE)
            negative.panY shouldBe (-0.5 plusOrMinus TOLERANCE)
        }

        "the same pixel drag pans half as far in fraction units at 2x zoom as at 1x zoom" {
            val atZoom1 = pan(ViewerCameraState.HOME, dx = 100f, dy = 0f)
            val homeAtZoom2 = ViewerCameraState.HOME.copy(zoom = 2.0)
            val atZoom2 = pan(homeAtZoom2, dx = 100f, dy = 0f)
            atZoom2.panX shouldBe (atZoom1.panX / 2.0 plusOrMinus TOLERANCE)
        }

        "a NaN/infinite pan delta or a non-positive canvas size leaves the state exactly unchanged" {
            val start = ViewerCameraState.HOME
            pan(start, dx = Float.NaN, dy = 0f) shouldBe start
            pan(start, dx = 0f, dy = Float.NaN) shouldBe start
            pan(start, dx = Float.POSITIVE_INFINITY, dy = 0f) shouldBe start
            pan(start, dx = 0f, dy = 0f, width = Double.NaN) shouldBe start
            pan(start, dx = 0f, dy = 0f, width = Double.POSITIVE_INFINITY) shouldBe start
            pan(start, dx = 0f, dy = 0f, width = 0.0) shouldBe start
            pan(start, dx = 0f, dy = 0f, width = -CW) shouldBe start
            pan(start, dx = 0f, dy = 0f, height = 0.0) shouldBe start
        }

        "every preset sets its pose and keeps zoom and pan".config(timeout = 60.seconds) {
            val start = ViewerCameraState(Camera.of(10.0, 10.0), 3.0, 0.2, -0.1)
            val expected =
                mapOf(
                    ViewPreset.ISO to (45.0 to Camera.ISOMETRIC.elevationDeg),
                    ViewPreset.FRONT to (270.0 to 0.0),
                    ViewPreset.BACK to (90.0 to 0.0),
                    ViewPreset.RIGHT to (0.0 to 0.0),
                    ViewPreset.LEFT to (180.0 to 0.0),
                    ViewPreset.TOP to (270.0 to 89.0),
                    ViewPreset.BOTTOM to (270.0 to -89.0),
                )
            expected.keys shouldBe ViewPreset.entries.toSet()
            for ((p, pose) in expected) {
                val next = CameraInteraction.preset(p, start)
                next.camera.azimuthDeg shouldBe pose.first
                next.camera.elevationDeg shouldBe pose.second
                next.zoom shouldBe 3.0
                next.panX shouldBe 0.2
                next.panY shouldBe -0.1
            }
            (CameraInteraction.preset(ViewPreset.ISO, start).camera === Camera.ISOMETRIC) shouldBe true
        }

        "clamped bounds zoom and pan and keeps a valid state".config(timeout = 60.seconds) {
            val low = CameraInteraction.clamped(ViewerCameraState(Camera.ISOMETRIC, 0.001, -3.0, 3.0))
            low.zoom shouldBe CameraInteraction.MIN_ZOOM
            low.panX shouldBe -CameraInteraction.MAX_PAN_FRACTION
            low.panY shouldBe CameraInteraction.MAX_PAN_FRACTION
            CameraInteraction.clamped(ViewerCameraState(Camera.ISOMETRIC, 500.0)).zoom shouldBe
                CameraInteraction.MAX_ZOOM
            CameraInteraction.clamped(ViewerCameraState.HOME) shouldBe ViewerCameraState.HOME
        }

        "an azimuth of -30 degrees is normalised to 330".config(timeout = 60.seconds) {
            val state = ViewerCameraState(Camera.of(-30.0, 0.0), 1.0)
            CameraInteraction.clamped(state).camera.azimuthDeg shouldBe (330.0 plusOrMinus TOLERANCE)
        }

        "reset zeroes an accumulated pan" {
            var state = ViewerCameraState.HOME
            state = pan(state, dx = 50f, dy = 50f)
            CameraInteraction.reset() shouldBe ViewerCameraState.HOME
            ViewerCameraState.HOME.panX shouldBe 0.0
            ViewerCameraState.HOME.panY shouldBe 0.0
        }
    })
