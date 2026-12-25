package dev.kstep.render.drawing

import dev.kstep.geometry.drawing.DrawingDimensions
import dev.kstep.geometry.drawing.DrawingSection
import dev.kstep.geometry.drawing.DrawingSheet
import dev.kstep.geometry.drawing.DrawingView
import dev.kstep.geometry.drawing.LineKind
import dev.kstep.geometry.drawing.ProjectedPolyline
import dev.kstep.geometry.drawing.ProjectedView
import dev.kstep.geometry.drawing.ProjectionMethod
import dev.kstep.geometry.drawing.ScaleChoice
import dev.kstep.geometry.drawing.SectionAxis
import dev.kstep.geometry.drawing.SectionFace
import dev.kstep.geometry.drawing.SheetSize
import dev.kstep.geometry.drawing.ViewCenterItem
import dev.kstep.geometry.drawing.ViewDirection
import dev.kstep.render.svg.DrawingSvgWriter
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain

/** ADR-0190 (S8): centre-line scoping and section-letter placement, from hand-built input (no OCCT). */
class DrawingS8DefectsTest :
    StringSpec({
        fun box(
            d: ViewDirection,
            w: Double,
            h: Double,
        ) = ProjectedView(
            d,
            listOf(ProjectedPolyline(LineKind.VISIBLE, doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h, 0.0, 0.0))),
        )

        fun sectionOf(
            name: String,
            axis: SectionAxis,
            offset: Double,
            parent: DrawingView,
            parentDir: ViewDirection,
            w: Double,
            h: Double,
        ): SectionInput {
            val def = DrawingSection(name, axis, offset)
            val outer = doubleArrayOf(0.0, 0.0, w, 0.0, w, h, 0.0, h)
            return SectionInput(
                def,
                box(ViewDirection.TOP, w, h),
                listOf(SectionFace(listOf(outer))),
                parent,
                def.traceIn(parentDir, ProjectionMethod.FIRST_ANGLE),
            )
        }

        fun lay(
            views: Map<DrawingView, ProjectedView>,
            sections: List<SectionInput>,
            dims: DrawingDimensions? = null,
            centerlines: CenterlineInput? = null,
        ) = DrawingLayout.arrange(
            views,
            ProjectionMethod.FIRST_ANGLE,
            DrawingSheet(SheetSize.A3),
            ScaleChoice.parse("1:1"),
            null,
            dims,
            sections,
            centerlines,
        )

        "D1: a centre line of the side view is kept when only the front view carries the cutting-plane mark" {
            val views =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 40.0),
                    DrawingView.SIDE to box(ViewDirection.LEFT, 30.0, 40.0),
                )
            val sec = sectionOf("A", SectionAxis.Z, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 60.0, 30.0)
            val input = CenterlineInput(mapOf(DrawingView.SIDE to listOf(ViewCenterItem.Line(0.0, 20.0, 30.0, 20.0))))
            val d = lay(views, listOf(sec), centerlines = input)
            val chainY = d.cuttingPlanes.single().thickEnds[0][1]
            val sideOffsetY = d.views.first { it.view == DrawingView.SIDE }.offsetY
            (sideOffsetY - 20.0) shouldBe chainY
            d.centerlines.size shouldBe 1
        }

        "D1: the kept side-view centre line is in the rendered SVG with the chain dash" {
            val views =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 40.0),
                    DrawingView.SIDE to box(ViewDirection.LEFT, 30.0, 40.0),
                )
            val sec = sectionOf("A", SectionAxis.Z, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 60.0, 30.0)
            val input = CenterlineInput(mapOf(DrawingView.SIDE to listOf(ViewCenterItem.Line(0.0, 20.0, 30.0, 20.0))))
            val svg = DrawingSvgWriter.write(lay(views, listOf(sec), centerlines = input))
            svg shouldContain "stroke-dasharray=\"${CenterLines.DASH_SVG}\""
            svg shouldContain "id=\"centerlines\""
        }

        "D1: a centre line of the parent view on its own mark is still dropped" {
            val views =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 40.0),
                    DrawingView.SIDE to box(ViewDirection.LEFT, 30.0, 40.0),
                )
            val sec = sectionOf("A", SectionAxis.Z, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 60.0, 30.0)
            val input = CenterlineInput(mapOf(DrawingView.FRONT to listOf(ViewCenterItem.Line(0.0, 20.0, 60.0, 20.0))))
            lay(views, listOf(sec), centerlines = input).centerlines.size shouldBe 0
        }

        "D1: a section view keeps a centre line on the line of its parent's mark" {
            val views =
                mapOf(
                    DrawingView.FRONT to box(ViewDirection.FRONT, 60.0, 40.0),
                    DrawingView.SIDE to box(ViewDirection.LEFT, 30.0, 40.0),
                )
            val sec = sectionOf("A", SectionAxis.Z, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 60.0, 30.0)
            val d0 = lay(views, listOf(sec))
            val chainY = d0.cuttingPlanes.single().thickEnds[0][1]
            val s = d0.sections.single()
            // a section-view line placed on exactly the sheet y of the parent's mark
            val viewY = (s.offsetY - chainY) / s.scale
            val input =
                CenterlineInput(emptyMap(), mapOf("A" to listOf(ViewCenterItem.Line(0.0, viewY, 60.0, viewY))))
            lay(views, listOf(sec), centerlines = input).centerlines.size shouldBe 1
        }

        "D2: the lower section letter does not overlap the width dimension value" {
            val views = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 40.0, 20.0))
            val sec = sectionOf("A", SectionAxis.X, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 20.0, 20.0)
            val d = lay(views, listOf(sec), dims = DrawingDimensions(true))
            val dimText = d.dimensions.first { it.horizontal }.text
            val tw = TitleBlockText.widthMm(dimText.text, dimText.fontSizeMm)
            val dimBox = doubleArrayOf(dimText.x, dimText.y - dimText.fontSizeMm, dimText.x + tw, dimText.y)
            for (l in d.cuttingPlanes.single().letters) {
                val lw = TitleBlockText.widthMm(l.text, l.fontSizeMm)
                val c = 1.0
                val overlapX = l.x - c < dimBox[2] && dimBox[0] < l.x + lw + c
                val overlapY = l.y - l.fontSizeMm - c < dimBox[3] && dimBox[1] < l.y + c
                (overlapX && overlapY) shouldBe false
            }
        }

        fun boxesOverlap(
            l: DimensionTextItem,
            obstacles: List<DoubleArray>,
            clear: Double,
        ): Boolean {
            val lw = TitleBlockText.widthMm(l.text, l.fontSizeMm)
            return obstacles.any {
                l.x - clear < it[2] &&
                    it[0] < l.x + lw + clear &&
                    l.y - l.fontSizeMm - clear < it[3] &&
                    it[1] < l.y + clear
            }
        }

        "D2: letters keep 1 mm clear of every dimension element (vertical and horizontal cut)" {
            for (axis in listOf(SectionAxis.X to ViewDirection.FRONT, SectionAxis.Z to ViewDirection.FRONT)) {
                val views = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 40.0, 20.0))
                val sec =
                    sectionOf(
                        "A",
                        axis.first,
                        if (axis.first ==
                            SectionAxis.X
                        ) {
                            20.0
                        } else {
                            10.0
                        },
                        DrawingView.FRONT,
                        axis.second,
                        20.0,
                        20.0,
                    )
                val d = lay(views, listOf(sec), dims = DrawingDimensions(true))
                val obs = CuttingPlaneMarks.dimensionObstacles(d.dimensions)
                for (l in d.cuttingPlanes.single().letters) boxesOverlap(l, obs, 1.0) shouldBe false
                d.warnings.none { it.contains("letter overlaps") } shouldBe true
            }
        }

        "D2: a cut at 25 percent of the width needs no move, letters equal the obstacle-free placement" {
            val views = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 40.0, 20.0))
            val sec = sectionOf("A", SectionAxis.X, 10.0, DrawingView.FRONT, ViewDirection.FRONT, 20.0, 20.0)
            val d = lay(views, listOf(sec), dims = DrawingDimensions(true))
            val parent = d.views.single()
            val plain = CuttingPlaneMarks.build(parent, sec.trace, "A")
            val got = d.cuttingPlanes.single().letters
            // the bottom letter of a cut at 25 percent: compare each letter with the plain placement where no collision exists
            val obs = CuttingPlaneMarks.dimensionObstacles(d.dimensions)
            for ((a, b) in got.zip(plain.letters)) {
                if (!boxesOverlap(b, obs, 1.0)) {
                    a.x shouldBe b.x
                    a.y shouldBe b.y
                }
            }
        }

        "D2: without dimensions the layout bytes are unchanged by the obstacle logic" {
            val views = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 40.0, 20.0))
            val sec = sectionOf("A", SectionAxis.X, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 20.0, 20.0)
            val d = lay(views, listOf(sec))
            val plain = CuttingPlaneMarks.build(d.views.single(), sec.trace, "A")
            for ((a, b) in d.cuttingPlanes
                .single()
                .letters
                .zip(plain.letters)) {
                a.x shouldBe b.x
                a.y shouldBe b.y
            }
        }

        "D2: the sheet size does not change and the result is deterministic" {
            val views = mapOf(DrawingView.FRONT to box(ViewDirection.FRONT, 40.0, 20.0))
            val sec = sectionOf("A", SectionAxis.X, 20.0, DrawingView.FRONT, ViewDirection.FRONT, 20.0, 20.0)
            val a = lay(views, listOf(sec), dims = DrawingDimensions(true))
            val b = lay(views, listOf(sec), dims = DrawingDimensions(true))
            DrawingSvgWriter.write(a) shouldBe DrawingSvgWriter.write(b)
            a.widthMm shouldBe b.widthMm
        }

        "D2: K3 is used when K1 and K2 are blocked and clears the whole obstacle strip" {
            val view = PlacedView(DrawingView.FRONT, box(ViewDirection.FRONT, 40.0, 20.0), 100.0, 100.0, 1.0)
            val trace =
                dev.kstep.geometry.drawing
                    .SectionTrace(true, 20.0, 1)
            // letter K1 at the bottom end: x 117.. , baseline ~ 100+3+1.5+5. a wall of obstacles below the view
            val wall = doubleArrayOf(90.0, 103.0, 140.0, 118.0)
            val ok = ArrayList<String>()
            val m = CuttingPlaneMarks.build(view, trace, "A", listOf(wall), ok)
            val bottom = m.letters[1]
            (bottom.y - bottom.fontSizeMm >= 118.0 + 1.0 - 1e-9) shouldBe true
            ok shouldBe emptyList()
            // an obstacle that also lies at every candidate and beyond: tall column over the whole strip
            val tall = doubleArrayOf(80.0, 90.0, 160.0, 500.0)
            val warn = ArrayList<String>()
            CuttingPlaneMarks.build(view, trace, "A", listOf(tall), warn)
            // K3 clears every obstacle crossing the letter strip, so the defensive overlap warning stays silent
            warn shouldBe emptyList()
            val moved = CuttingPlaneMarks.build(view, trace, "A", listOf(tall), warn).letters[1]
            (moved.y - moved.fontSizeMm >= 500.0 + 1.0 - 1e-9) shouldBe true
        }

        "D2: dimensionObstacles boxes for unrotated and rotated texts" {
            val text0 = DimensionTextItem(10.0, 20.0, 3.5, "40", 0.0)
            val textR = DimensionTextItem(50.0, 30.0, 3.5, "20", -90.0)
            val dims =
                listOf(
                    PlacedDimension(
                        "v",
                        true,
                        40.0,
                        emptyList(),
                        doubleArrayOf(0.0, 0.0, 1.0, 0.0),
                        emptyList(),
                        text0,
                    ),
                    PlacedDimension(
                        "v",
                        false,
                        20.0,
                        emptyList(),
                        doubleArrayOf(0.0, 0.0, 0.0, 1.0),
                        emptyList(),
                        textR,
                    ),
                )
            val boxes = CuttingPlaneMarks.dimensionObstacles(dims)
            val tw = TitleBlockText.widthMm("40", 3.5)
            boxes[1].toList() shouldBe listOf(10.0, 20.0 - 3.5, 10.0 + tw, 20.0)
            boxes[3].toList() shouldBe listOf(50.0 - 3.5, 30.0 - tw, 50.0, 30.0)
        }
    })
