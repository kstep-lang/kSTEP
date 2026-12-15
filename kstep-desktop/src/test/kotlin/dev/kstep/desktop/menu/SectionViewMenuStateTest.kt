package dev.kstep.desktop.menu

import dev.kstep.desktop.pick.SectionViewExport
import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.shouldBe

class SectionViewMenuStateTest :
    StringSpec({
        fun ctx(refusal: String?) =
            MenuContext(scriptOpen = true, knowledgeOpen = false, exportEnabled = true, sectionExportRefusal = refusal)

        fun state(refusal: String?) = stateOf(FileAction.EXPORT_SECTION_VIEW, ctx(refusal))

        "enabled only for a section that can be saved, otherwise with the reason" {
            state(null) shouldBe ActionState(true, null)
            state(SectionViewExport.NO_SECTION).reason shouldBe "No section active"
            state(SectionViewExport.NO_GEOMETRY).reason shouldBe "No geometry"
            state(SectionViewExport.CONTOUR).reason shouldBe "Contour sections cannot be saved as a STEP view yet."
            state(SectionViewExport.BOX_3_AXES).reason shouldBe SectionViewExport.BOX_3_AXES
            state(SectionViewExport.STALE_PREVIEW).reason shouldBe "Update the preview first."
        }

        "the reasons of the plain export come first" {
            stateOf(FileAction.EXPORT_SECTION_VIEW, ctx(null).copy(exportRunning = true)).reason shouldBe
                MenuReasons.EXPORT_RUNNING
        }
    })
