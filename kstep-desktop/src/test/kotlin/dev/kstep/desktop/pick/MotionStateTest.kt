package dev.kstep.desktop.pick

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class MotionStateTest :
    StringSpec({
        val motion = MotionScenes.model()

        "a value goes to the nearest stop, the start and foreign values are null" {
            reconcile(MotionSelection("slide", 60.0), motion) shouldBe MotionSelection("slide", 50.0)
            reconcile(MotionSelection("slide", 10.0), motion) shouldBe MotionSelection("slide", null)
            reconcile(MotionSelection("slide", 300.0), motion) shouldBe MotionSelection("slide", null)
            reconcile(MotionSelection("gone", 50.0), motion) shouldBe MotionSelection("slide", null)
            reconcile(MotionSelection("slide", 50.0), null) shouldBe MotionSelection()
        }

        "only a section and the explosion pause" {
            motionPause(false, 0) shouldBe null
            motionPause(true, 0) shouldBe MotionPause.SECTION
            motionPause(false, 1) shouldBe MotionPause.EXPLODED
        }

        "the remedy is the first step that is enough" {
            motionRemedy(0f, true, true, false, 0f) shouldBe "Close AI panel"
            motionRemedy(10f, false, true, false, 300f) shouldBe "Hide assembly tree"
            // the feature list would take the space of the tree
            motionRemedy(100f, false, true, true, 500f) shouldBe "Hide assembly tree"
            motionRemedy(100f, false, true, true, 481f) shouldBe "Hide assembly tree"
            motionRemedy(10f, false, true, true, 200f) shouldBe "Widen window"
            motionRemedy(100f, false, false, false, 100f) shouldBe "Widen window"
            motionRemedyDetail(true, false) shouldBe
                "Not enough room for the slider. Close the AI panel, drag the divider or widen the window."
        }

        "values are written without a locale and with a typographic minus" {
            val freedom = MotionScenes.linearAxis()
            MotionText.valueLine(freedom, 50.0) shouldBe "slide 50 mm · spindle −3600° (−10 rev)"
            MotionText.valueLine(freedom, null) shouldBe "slide 0 mm · spindle 0°"
            MotionText.number(1.23456) shouldBe "1.235"
            MotionText.sliderState(freedom, 50.0, null) shouldBe
                "50 mm, range 0 to 250 mm, spindle −3600 degrees"
            MotionText.sliderState(freedom, null, null) shouldBe "Start position, 0 mm, range 0 to 250 mm"
            MotionText.hints(freedom, MotionScenes.withRefused().notDrivable) shouldBe
                listOf("Turns >90° per step; may look wrong.", "Not movable: x (no range)")
        }
    })
