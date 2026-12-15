package dev.kstep.desktop.mcp

import io.kotest.core.spec.style.StringSpec
import io.kotest.matchers.collections.shouldNotContain
import io.kotest.matchers.shouldBe
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonPrimitive

private const val TOOL = "kstep_desktop_export_section_view"

class McpSectionViewToolTest :
    StringSpec({
        fun FakeFilePort.args() = """{"expectedRevision":"${revisionOf(text)}"}"""

        "files switch off: FILES_DISABLED and the port is not asked" {
            withFileRig(files = false) { rig ->
                rig.call(TOOL, rig.port.args()).code shouldBe "FILES_DISABLED"
                rig.port.log shouldBe emptyList()
            }
        }

        "a refused section is NOT_AVAILABLE with the fixed text and asks nothing" {
            withFileRig { rig ->
                rig.port.dirty = false
                for (reason in listOf("no section active", "contour sections are not supported")) {
                    rig.port.sectionPlan = McpSectionViewPlan.Refused(reason)
                    val r = rig.call(TOOL, rig.port.args())
                    r.code shouldBe "NOT_AVAILABLE"
                    r.body
                        .getValue("reason")
                        .jsonPrimitive.content shouldBe reason
                }
                rig.port.sectionPlan = McpSectionViewPlan.Exists
                rig.call(TOOL, rig.port.args()).code shouldBe "EXISTS"
                rig.port.sectionPlan = McpSectionViewPlan.NoFolder
                rig.call(TOOL, rig.port.args()).code shouldBe "NOT_AVAILABLE"
                rig.seen.size shouldBe 0
                rig.port.log shouldNotContain "startSectionView"
            }
        }

        "unsaved changes and a bad name are refused before the plan; deny starts nothing" {
            withFileRig { rig ->
                rig.denyAll()
                rig.call(TOOL, rig.port.args()).code shouldBe "UNSAVED_CHANGES"
                rig.port.dirty = false
                rig
                    .call(TOOL, """{"name":"../x","expectedRevision":"${revisionOf(rig.port.text)}"}""")
                    .code shouldBe "INVALID_NAME"
                rig.port.log shouldNotContain "planSectionView"
                rig.call(TOOL, rig.port.args()).code shouldBe "DENIED"
                rig.port.log shouldNotContain "startSectionView"
            }
        }

        "success asks first, then starts, and names the view and the plane count, never a path" {
            withFileRig { rig ->
                rig.port.dirty = false
                rig.allowAll()
                val r = rig.call(TOOL, rig.port.args())
                r.isError shouldBe false
                r.body
                    .getValue("exported")
                    .jsonPrimitive.boolean shouldBe true
                r.body
                    .getValue("viewName")
                    .jsonPrimitive.content shouldBe "kSTEP section X 40 %"
                r.body
                    .getValue("planeCount")
                    .jsonPrimitive.int shouldBe 1
                looksLikePath(r.body) shouldBe false
                rig.seen.single().action shouldBe McpFileAction.EXPORT_SECTION_VIEW
                rig.seen.single().scope shouldBe
                    "Export section view (X 40 %, planes: 1) as STEP. New file, never replaces an existing one"
            }
        }

        "a section that changed between plan and start is STALE_REVISION" {
            withFileRig { rig ->
                rig.port.dirty = false
                rig.allowAll()
                rig.port.startResult = McpExportStart.Stale
                rig.call(TOOL, rig.port.args()).code shouldBe "STALE_REVISION"
                rig.port.log shouldNotContain "awaitExport"
            }
        }
    })
