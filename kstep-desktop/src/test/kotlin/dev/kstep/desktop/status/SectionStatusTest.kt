package dev.kstep.desktop.status

import dev.kstep.desktop.pick.SectionMode
import dev.kstep.desktop.pick.SectionState
import dev.kstep.desktop.pick.sectionSummary
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

class SectionStatusTest :
    StringSpec({
        "the texts of the section segment" {
            sectionStatusText(SectionState.OFF, true) shouldBe ""
            sectionStatusText(SectionState(SectionMode.X, 40.0), false) shouldBe "Section X 40 %"
            sectionStatusText(SectionState(SectionMode.Box), false) shouldBe "Section box"
            sectionStatusText(SectionState(SectionMode.Box), true) shouldBe "Computing section…"
            sectionStatusText(SectionState(SectionMode.X), false, true) shouldBe "Section could not be computed"
            sectionWarningText(null) shouldBe ""
            val empty = SectionState(SectionMode.Contour)
            sectionStatusText(empty, false) shouldBe "No contour yet"
            val triangle = empty.copy(contourPoints = doubleArrayOf(0.0, 0.0, 50.0, 0.0, 0.0, 50.0, 9.0, 9.0, 1.0, 9.0))
            sectionStatusText(triangle, false) shouldBe "Section contour Z, 5 points"
            sectionStatusText(triangle, false, true) shouldBe "Contour could not be computed"
            sectionSummary(triangle) shouldBe "Contour Z"
        }

        "at most ten names" {
            uncappedDetail(emptyList()) shouldBe ""
            uncappedDetail(List(12) { "p$it" }) shouldBe "No cap: p0, p1, p2, p3, p4, p5, p6, p7, p8, p9, …"
        }

        "the section segment is never dropped and the warning brings its names to the tooltip" {
            val segments =
                StatusSegments.build(
                    knowledgeLabel = null,
                    runState = "● Ok",
                    durationMs = 12,
                    triangles = 100,
                    triangleWarning = null,
                    note = null,
                    transientNotice = null,
                    aiStatus = null,
                    hidden = 0,
                    transparent = 0,
                    dirty = false,
                    section = "Section X 40 %",
                    sectionWarning = "1 part not closed (open mesh)",
                    sectionDetail = "No cap: shell",
                )
            val narrow = StatusSegments.fit(segments, 5)
            narrow.shown shouldContain "Section X 40 %"
            narrow.detail shouldBe "No cap: shell"
        }
    })
