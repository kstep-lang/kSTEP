package dev.kstep.desktop.menu

import dev.kstep.desktop.status.SegmentPriority
import dev.kstep.desktop.status.StatusSegments
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** "Reset Motion" in the View menu and the motion segment of the status line (ADR-0225). */
class MotionMenuStatusTest :
    StringSpec({
        val entry = MenuEntry.ViewItem(ViewAction.RESET_MOTION)

        fun ctx(motionSet: Boolean) =
            MenuContext(
                scriptOpen = true,
                knowledgeOpen = false,
                exportEnabled = true,
                motionPresent = true,
                motionSet = motionSet,
            )

        "Reset Motion is listed only while the model has a mechanism that can be moved" {
            viewMenu(motionPresent = true) shouldContain entry
            viewMenu(motionPresent = false) shouldNotContain entry
        }

        "Reset Motion is enabled only for a moved mechanism, otherwise with the reason" {
            stateOf(ViewAction.RESET_MOTION, ctx(true)) shouldBe ActionState(true, null)
            stateOf(ViewAction.RESET_MOTION, ctx(false)) shouldBe
                ActionState(false, MenuReasons.NO_MOTION_SET)
        }

        "the motion segment is essential and stays in the narrowest status line" {
            val segments =
                StatusSegments.build(
                    knowledgeLabel = "Knowledge",
                    runState = "● Ok",
                    durationMs = 1234L,
                    triangles = 12345,
                    triangleWarning = "Large model",
                    note = "A note",
                    transientNotice = "Saved",
                    aiStatus = "AI ready",
                    hidden = 0,
                    transparent = 0,
                    dirty = false,
                    motion = "Moved: slide 50 mm",
                )
            segments.single { it.text == "Moved: slide 50 mm" }.priority shouldBe SegmentPriority.ESSENTIAL
            StatusSegments.fit(segments, 0).shown shouldContain "Moved: slide 50 mm"
        }
    })
