package dev.kstep.desktop.pick

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf

private val FRAME = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(10.0, 20.0, 30.0))

class SectionViewExportTest :
    StringSpec({
        fun refused(
            state: SectionState,
            frame: SectionFrame? = FRAME,
            saved: Boolean = true,
        ) = SectionViewExport.plan(state, frame, saved).shouldBeInstanceOf<SectionViewPlan.Refused>().reason

        fun ready(state: SectionState) =
            SectionViewExport.plan(state, FRAME, true).shouldBeInstanceOf<SectionViewPlan.Ready>()

        fun box(
            min: DoubleArray,
            max: DoubleArray,
        ) = SectionState(SectionMode.Box, boxMinPercent = min, boxMaxPercent = max)

        "what cannot be saved is refused with a fixed text" {
            refused(SectionState.OFF) shouldBe SectionViewExport.NO_SECTION
            refused(SectionState(SectionMode.Contour)) shouldBe SectionViewExport.CONTOUR
            refused(SectionState(SectionMode.X), frame = null) shouldBe SectionViewExport.NO_GEOMETRY
            refused(SectionState(SectionMode.Box)) shouldBe SectionViewExport.BOX_3_AXES
            refused(SectionState(SectionMode.X), saved = false) shouldBe SectionViewExport.STALE_PREVIEW
            refused(box(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(100.0, 100.0, 100.0))) shouldBe
                SectionViewExport.NO_SECTION
        }

        "a plane keeps the side its normal points into, at the position of the frame" {
            val below = ready(SectionState(SectionMode.X, 40.0, SectionKeep.Below))
            val plane = below.spec.planes.single()
            plane.ox shouldBe FRAME.world(0, 40.0)
            plane.nx shouldBe -1.0
            plane.ny shouldBe 0.0
            below.viewName shouldBe "kSTEP section X 40 %"
            below.modeLabel shouldBe "X 40 %"
            below.planeCount shouldBe 1
            // the eye is on the removed side and looks at the cut face
            below.spec.camera.dx shouldBe -1.0
            (below.spec.camera.ex > plane.ox) shouldBe true
            val above = ready(SectionState(SectionMode.Z, 25.0, SectionKeep.Above)).spec
            above.planes.single().nz shouldBe 1.0
            above.planes.single().oz shouldBe 7.5
            // looking along z, up cannot be z
            above.camera.uy shouldBe 1.0
        }

        "a box over two axes gives four planes with inward normals; sides at 0 or 100 percent are left out" {
            val two = ready(box(doubleArrayOf(25.0, 25.0, 0.0), doubleArrayOf(75.0, 75.0, 100.0)))
            two.planeCount shouldBe 4
            two.spec.planes.map { listOf(it.nx, it.ny, it.nz) } shouldBe
                listOf(
                    listOf(1.0, 0.0, 0.0),
                    listOf(-1.0, 0.0, 0.0),
                    listOf(0.0, 1.0, 0.0),
                    listOf(0.0, -1.0, 0.0),
                )
            two.viewName shouldBe "kSTEP section custom box"
            ready(box(doubleArrayOf(0.0, 20.0, 0.0), doubleArrayOf(100.0, 100.0, 100.0))).planeCount shouldBe 1
        }

        "a symmetric box is named by its size and the names are printable ASCII" {
            val name = SectionViewExport.viewName(SectionMachine.withBoxSize(SectionState(SectionMode.Box), 60.0))
            name shouldBe "kSTEP section box 60 %"
            (name.length <= 64 && name.all { it.code in 0x20..0x7E }) shouldBe true
            // rounded like the label in the toolbar, not cut off
            val half = SectionMachine.withBoxSize(SectionState(SectionMode.Box), 49.6)
            SectionViewExport.viewName(half) shouldBe "kSTEP section box 50 %"
        }

        "a dialog writes its view only while section, frame and preview are still the planned ones" {
            val opened = SectionState(SectionMode.X, 40.0)
            val requested = ready(opened).spec

            fun stale(
                state: SectionState,
                frame: SectionFrame = FRAME,
                saved: Boolean = true,
            ) = SectionViewExport.staleReason(SectionViewExport.plan(state, frame, saved), requested)

            stale(opened) shouldBe null
            stale(SectionState(SectionMode.Y, 70.0)) shouldBe SectionViewExport.SECTION_CHANGED
            stale(SectionState(SectionMode.X, 41.0)) shouldBe SectionViewExport.SECTION_CHANGED
            val moved = SectionFrame(doubleArrayOf(0.0, 0.0, 0.0), doubleArrayOf(12.0, 20.0, 30.0))
            stale(opened, frame = moved) shouldBe SectionViewExport.SECTION_CHANGED
            stale(opened, saved = false) shouldBe SectionViewExport.STALE_PREVIEW
            stale(SectionState.OFF) shouldBe SectionViewExport.NO_SECTION
        }
    })
