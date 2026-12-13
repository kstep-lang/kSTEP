package dev.kstep.desktop.status

import dev.kstep.desktop.menu.MenuReasons
import dev.kstep.desktop.menu.explodeTooltip
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.string.shouldNotContain
import kotlin.time.Duration.Companion.seconds

class ExplodeTextsTest :
    StringSpec({
        fun status(percent: Int) =
            StatusSegments.build(
                knowledgeLabel = null,
                runState = "● Ok",
                durationMs = 12L,
                triangles = 100,
                triangleWarning = null,
                note = "A rather long note about the model",
                transientNotice = null,
                aiStatus = null,
                hidden = 0,
                transparent = 0,
                dirty = false,
                explodedPercent = percent,
            )

        "the tooltip names the percentage or the reason".config(timeout = 60.seconds) {
            explodeTooltip(8, null) shouldBe "Exploded view: 40 % (H fits the view)"
            explodeTooltip(0, MenuReasons.NO_PART_LIST) shouldBe "Exploded view — No part list for this preview"
            explodeTooltip(0, MenuReasons.SINGLE_PART) shouldBe
                "Exploded view — Needs an assembly with at least two parts"
            explodeTooltip(0, MenuReasons.NO_SPREAD) shouldBe "Exploded view — All parts share one centre"
        }

        "the status line says that the view is exploded, also when narrow".config(timeout = 60.seconds) {
            StatusSegments.fit(status(0), 1000).shown shouldNotContain "Exploded"
            StatusSegments.fit(status(40), 1000).shown shouldContain "Exploded view 40 %"
            StatusSegments.fit(status(40), 5).shown shouldContain "Exploded view 40 %"
        }
    })
